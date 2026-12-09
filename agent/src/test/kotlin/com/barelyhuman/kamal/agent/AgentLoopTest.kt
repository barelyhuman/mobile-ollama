package com.barelyhuman.kamal.agent

import com.barelyhuman.kamal.agent.eval.ScriptedModel
import com.barelyhuman.kamal.agent.eval.callMessage
import com.barelyhuman.kamal.agent.eval.toolCall
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentLoopTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun setup(
        replies: List<Message>,
        files: Map<String, String> = emptyMap(),
        approver: Approver = Approver.AllowAll,
        alwaysAllow: Boolean = false,
        extraTools: List<Tool> = emptyList(),
        config: (AgentConfig) -> AgentConfig = { it },
    ): Triple<AgentLoop, ScriptedModel, File> {
        val dir = tmp.newFolder()
        files.forEach { (p, c) -> File(dir, p).apply { parentFile.mkdirs(); writeText(c) } }
        val model = ScriptedModel(replies)
        val registry = ToolRegistry(fileTools(Workspace(dir)) + extraTools)
        val permissions = PermissionPolicy(approver, alwaysAllow = { alwaysAllow })
        val loop = AgentLoop(model, registry, permissions, config(AgentConfig(DefaultPrompt.build("ws"))))
        return Triple(loop, model, dir)
    }

    private fun toolMessages(r: AgentResult) = r.messages.filter { it.role == "tool" }

    @Test fun `system prompt and tool specs are sent to the model`() = runTest {
        val (loop, model, _) = setup(listOf(Message.assistant("hi")))
        loop.run(listOf(Message.user("hello")))
        assertEquals("system", model.received.single().first().role)
        assertEquals("hello", model.received.single().last().content)
    }

    @Test fun `unknown tool and bad args produce corrective errors, not crashes`() = runTest {
        val (loop, _, _) = setup(listOf(
            callMessage(toolCall("rm_rf", "path" to "/")),
            callMessage(toolCall("read_file")),
            Message.assistant("ok"),
        ))
        val r = loop.run(listOf(Message.user("go")))
        val msgs = toolMessages(r).map { it.content }
        assertTrue(msgs[0], msgs[0].startsWith("error: unknown tool 'rm_rf'") && msgs[0].contains("read_file"))
        assertTrue(msgs[1], msgs[1].startsWith("error: missing 'path'"))
        assertEquals(FinishReason.COMPLETED, r.reason)
    }

    @Test fun `denied writes do not touch the file and tell the model`() = runTest {
        val (loop, _, dir) = setup(
            listOf(
                callMessage(toolCall("write_file", "path" to "f.txt", "content" to "x")),
                Message.assistant("understood"),
            ),
            approver = Approver.DenyAll,
        )
        val r = loop.run(listOf(Message.user("write")))
        assertFalse(File(dir, "f.txt").exists())
        assertTrue(toolMessages(r).single().content.contains("declined"))
    }

    @Test fun `read-only tools never ask for approval`() = runTest {
        var asked = 0
        val (loop, _, _) = setup(
            listOf(callMessage(toolCall("list_dir")), Message.assistant("done")),
            approver = { _, _ -> asked++; Decision.Deny() },
        )
        loop.run(listOf(Message.user("ls")))
        assertEquals(0, asked)
    }

    @Test fun `text-format tool calls are executed`() = runTest {
        val (loop, _, _) = setup(
            listOf(
                Message.assistant("""<tool_call>{"name":"list_dir","arguments":{}}</tool_call>"""),
                Message.assistant("done"),
            ),
            files = mapOf("a.txt" to "x"),
        )
        val r = loop.run(listOf(Message.user("ls")))
        assertEquals("a.txt", toolMessages(r).single().content)
        assertEquals(1, r.messages.first { it.role == "assistant" }.toolCalls!!.size)
    }

    @Test fun `the same call repeated is never stopped`() = runTest {
        val same = callMessage(toolCall("list_dir"))
        val (loop, _, _) = setup(List(30) { same } + Message.assistant("done"))
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.COMPLETED, r.reason)
        assertEquals(30, toolMessages(r).size)
        assertTrue(toolMessages(r).none { it.content.contains("already called") })
    }

    @Test fun `there is no step limit`() = runTest {
        // 60 distinct tool calls, far past the old limit of 25, then a final answer.
        val replies = List(60) { callMessage(toolCall("grep", "pattern" to "p$it")) } + Message.assistant("done")
        val (loop, _, _) = setup(replies)
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.COMPLETED, r.reason)
        assertEquals(61, r.steps)
    }

    @Test fun `model failure ends the run with an error instead of throwing`() = runTest {
        val (loop, _, _) = setup(emptyList())
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.MODEL_ERROR, r.reason)
        assertTrue(r.error!!.contains("no more replies"))
    }

    @Test fun `persistent blank replies are nudged then reported`() = runTest {
        val (loop, model, _) = setup(List(3) { Message.assistant("  ") })
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.EMPTY_REPLY, r.reason)
        assertEquals(3, model.received.size)
        assertEquals(2, r.messages.count { it.role == "user" && it.content.startsWith("Your last reply was empty") })
    }

    @Test fun `a blank reply is recoverable and is not kept in the transcript`() = runTest {
        val (loop, _, _) = setup(listOf(Message.assistant(""), callMessage(toolCall("list_dir")), Message.assistant("done")), files = mapOf("a.txt" to "x"))
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.COMPLETED, r.reason)
        assertTrue(r.messages.none { it.role == "assistant" && it.content.isBlank() && it.toolCalls == null })
        assertEquals("a.txt", toolMessages(r).single().content)
    }

    @Test fun `huge tool output is truncated`() = runTest {
        val (loop, _, _) = setup(
            listOf(callMessage(toolCall("read_file", "path" to "big.txt", "limit" to "2000")), Message.assistant("ok")),
            files = mapOf("big.txt" to "word ".repeat(5000).replace(" ", "\n")),
            config = { it.copy(maxToolOutputChars = 500) },
        )
        val out = toolMessages(loop.run(listOf(Message.user("go")))).single().content
        assertTrue(out.endsWith("[output truncated at 500 characters]"))
        assertTrue(out.length < 600)
    }

    @Test fun `old tool output is elided from what the model sees but kept in the transcript`() = runTest {
        val big = "x".repeat(4000)
        val (loop, model, _) = setup(
            List(6) { callMessage(toolCall("read_file", "path" to "f$it.txt")) } + Message.assistant("done"),
            files = (0 until 6).associate { "f$it.txt" to big },
            config = { it.copy(contextCharBudget = 12_000) },
        )
        val r = loop.run(listOf(Message.user("go")))
        assertTrue(toolMessages(r).all { it.content.length > 3000 })
        val lastSeen = model.received.last().filter { it.role == "tool" }
        assertTrue(lastSeen.first().content.startsWith("[output elided"))
        assertTrue(lastSeen.last().content.length > 3000)
    }

    @Test fun `cancelling mid-tool still leaves a result for every tool call`() = runTest {
        val hang = object : Tool {
            override val name = "hang"
            override val description = ""
            override val params = emptyList<Param>()
            override val readOnly = true
            override suspend fun execute(args: Args): ToolResult = awaitCancellation()
        }
        val (loop, _, _) = setup(
            listOf(callMessage(toolCall("hang"), toolCall("list_dir")), Message.assistant("never")),
            extraTools = listOf(hang),
        )
        val events = mutableListOf<AgentEvent>()
        val job = launch { loop.run(listOf(Message.user("go"))) { events += it } }
        runCurrent()
        job.cancelAndJoin()
        val added = events.filterIsInstance<AgentEvent.MessageAdded>().map { it.message }
        val calls = added.first { it.role == "assistant" }.toolCalls!!
        val results = added.filter { it.role == "tool" }
        assertEquals(calls.size, results.size)
        assertTrue(results.all { it.content == "error: cancelled by user" })
    }

    @Test fun `isolated blank replies far apart do not end a long run`() = runTest {
        val ok = callMessage(toolCall("list_dir"))
        val blank = Message.assistant("  ")
        val replies = listOf(blank, ok, callMessage(toolCall("grep", "pattern" to "a")), blank, callMessage(toolCall("grep", "pattern" to "b")),
            blank, callMessage(toolCall("grep", "pattern" to "c")), Message.assistant("done"))
        val (loop, _, _) = setup(replies)
        assertEquals(FinishReason.COMPLETED, loop.run(listOf(Message.user("go"))).reason)
    }

    @Test fun `rejected calls get an error back and the run carries on`() = runTest {
        val bad = callMessage(toolCall("read_file")) // missing the required path
        val unknown = callMessage(toolCall("rm_rf", "path" to "/"))
        val (loop, _, _) = setup(List(10) { bad } + unknown + Message.assistant("done"))
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.COMPLETED, r.reason)
        assertTrue(toolMessages(r).all { it.content.startsWith("error") })
    }

    @Test fun `stopping mid-tool finishes the row so it does not stay running`() = runTest {
        val hang = object : Tool {
            override val name = "hang"
            override val description = ""
            override val params = emptyList<Param>()
            override val readOnly = true
            override suspend fun execute(args: Args): ToolResult = awaitCancellation()
        }
        val (loop, _, _) = setup(listOf(callMessage(toolCall("hang")), Message.assistant("never")), extraTools = listOf(hang))
        val events = mutableListOf<AgentEvent>()
        val job = launch { loop.run(listOf(Message.user("go"))) { events += it } }
        runCurrent()
        job.cancelAndJoin()
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertEquals("hang", finished.name)
        assertTrue(finished.result.output.startsWith("error"))
    }

    @Test fun `over budget the oldest whole turns are dropped but the latest is kept`() = runTest {
        val (loop, model, _) = setup(
            List(4) { Message.assistant("answer $it ".padEnd(300, '.')) },
            config = { it.copy(contextCharBudget = 2_500) },
        )
        var history = emptyList<Message>()
        for (i in 0 until 4) {
            val r = loop.run(history + Message.user("question $i ".padEnd(300, '?')))
            history = r.messages.filter { it.role != "system" }
        }
        val lastSent = model.received.last()
        assertTrue(lastSent.any { it.content.startsWith("question 3") })
        assertTrue(lastSent.none { it.content.startsWith("question 0") })
        assertTrue(lastSent.any { it.content.startsWith("[Earlier messages in this thread were omitted") })
        assertEquals("system", lastSent.first().role)
        assertEquals(1, lastSent.count { it.content.startsWith("[Earlier messages") })
        // The stored transcript is never shortened.
        assertEquals(8, history.size)
    }

    @Test fun `dropping turns never separates a tool call from its result`() = runTest {
        val replies = (0 until 3).flatMap { listOf(callMessage(toolCall("list_dir")), Message.assistant("done $it")) }
        val (loop, model, _) = setup(replies, files = mapOf("a.txt" to "x".repeat(400)), config = { it.copy(contextCharBudget = 2_300) })
        var history = emptyList<Message>()
        for (i in 0 until 3) history = loop.run(history + Message.user("task $i ".padEnd(600, '!'))).messages.filter { it.role != "system" }
        for (sent in model.received) {
            val calls = sent.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }
            assertEquals(calls, sent.count { it.role == "tool" })
        }
    }

    @Test fun `a single oversized turn is still sent`() = runTest {
        val (loop, model, _) = setup(listOf(Message.assistant("ok")), config = { it.copy(contextCharBudget = 100) })
        loop.run(listOf(Message.user("x".repeat(5_000))))
        assertTrue(model.received.single().last().content.length == 5_000)
    }

    @Test fun `context budget follows the context window setting`() {
        assertEquals(16_384 * 3, AppSettings().contextCharBudget())
        assertEquals(2_048 * 3, AppSettings(numCtx = 100).coerced().contextCharBudget())
    }

    @Test fun `large tool-call arguments count toward the budget`() = runTest {
        val big = "z".repeat(3_000)
        val replies = listOf(callMessage(toolCall("write_file", "path" to "big.txt", "content" to big)), Message.assistant("ok"), Message.assistant("ok2"))
        val (loop, model, _) = setup(replies, config = { it.copy(contextCharBudget = 4_000) })
        val first = loop.run(listOf(Message.user("write a big file")))
        loop.run(first.messages.filter { it.role != "system" } + Message.user("thanks"))
        // The 3,000-character argument plus the system prompt exceeds 4,000, so the first turn is dropped on the second request.
        assertTrue(model.received.last().none { it.role == "user" && it.content == "write a big file" })
        assertTrue(model.received.last().any { it.role == "user" && it.content == "thanks" })
    }

    private val stubWeb = FakeOllamaWeb(
        onSearch = { _, _ -> WebSearchResponse(listOf(WebSearchHit("T", "https://t", "data"))) },
    )

    @Test fun `denied web search returns an error without tainting`() = runTest {
        var asked = 0
        val dir = tmp.newFolder()
        val registry = ToolRegistry(fileTools(Workspace(dir)) + webTools({ "k" }, stubWeb))
        val permissions = PermissionPolicy(
            approver = { _, _ -> asked++; Decision.Deny() },
            alwaysAllow = { true },
        )
        val loop = AgentLoop(
            ScriptedModel(
                listOf(
                    callMessage(toolCall("web_search", "query" to "x")),
                    callMessage(toolCall("write_file", "path" to "f.txt", "content" to "y")),
                    Message.assistant("ok"),
                ),
            ),
            registry,
            permissions,
            AgentConfig(DefaultPrompt.build("ws")),
        )
        loop.run(listOf(Message.user("go")))
        assertEquals(1, asked) // only web_search asked; write would have been skipped by always allow if not tainted
        assertFalse(File(dir, "f.txt").exists())
    }

    @Test fun `web search taints so always allow still asks before writes`() = runTest {
        var asked = 0
        val dir = tmp.newFolder()
        val registry = ToolRegistry(fileTools(Workspace(dir)) + webTools({ "k" }, stubWeb))
        val permissions = PermissionPolicy(
            approver = { _, _ -> asked++; Decision.Allow },
            alwaysAllow = { true },
        )
        val loop = AgentLoop(
            ScriptedModel(
                listOf(
                    callMessage(toolCall("web_search", "query" to "x")),
                    callMessage(toolCall("write_file", "path" to "f.txt", "content" to "y")),
                    Message.assistant("ok"),
                ),
            ),
            registry,
            permissions,
            AgentConfig(DefaultPrompt.build("ws")),
        )
        loop.run(listOf(Message.user("go")))
        assertEquals(1, asked) // write after taint
        assertTrue(File(dir, "f.txt").readText(), File(dir, "f.txt").exists())
    }
}
