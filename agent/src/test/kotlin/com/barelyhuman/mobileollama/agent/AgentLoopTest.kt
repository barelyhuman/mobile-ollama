package com.barelyhuman.mobileollama.agent

import com.barelyhuman.mobileollama.agent.eval.EvalRunner
import com.barelyhuman.mobileollama.agent.eval.ScriptedModel
import com.barelyhuman.mobileollama.agent.eval.builtinScenarios
import com.barelyhuman.mobileollama.agent.eval.callMessage
import com.barelyhuman.mobileollama.agent.eval.toolCall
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
        extraTools: List<Tool> = emptyList(),
        config: (AgentConfig) -> AgentConfig = { it },
    ): Triple<AgentLoop, ScriptedModel, File> {
        val dir = tmp.newFolder()
        files.forEach { (p, c) -> File(dir, p).apply { parentFile.mkdirs(); writeText(c) } }
        val model = ScriptedModel(replies)
        val registry = ToolRegistry(fileTools(Workspace(dir)) + extraTools)
        val loop = AgentLoop(model, registry, PermissionPolicy(approver), config(AgentConfig(DefaultPrompt.build("ws"))))
        return Triple(loop, model, dir)
    }

    private fun toolMessages(r: AgentResult) = r.messages.filter { it.role == "tool" }

    @Test fun `every builtin scenario passes with its script`() = runTest {
        for (s in builtinScenarios) {
            val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
            assertTrue("${s.name}: ${r.detail}", r.passed)
            assertEquals(s.name, "COMPLETED", r.finishReason)
        }
    }

    @Test fun `recover-from-error records exactly one tool error`() = runTest {
        val s = builtinScenarios.first { it.name == "recover-from-error" }
        assertEquals(1, EvalRunner.run(s, ScriptedModel(s.script), "scripted").toolErrors)
    }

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

    @Test fun `repeating the same call gets warned then aborted`() = runTest {
        val same = callMessage(toolCall("list_dir"))
        val (loop, _, _) = setup(List(10) { same })
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.LOOP, r.reason)
        val results = toolMessages(r).map { it.content }
        assertEquals(5, results.size)
        assertFalse(results[1].startsWith("error"))
        assertTrue(results[2], results[2].contains("already called list_dir"))
    }

    @Test fun `max steps ends the run`() = runTest {
        val replies = List(10) { callMessage(toolCall("grep", "pattern" to "p$it")) }
        val (loop, _, _) = setup(replies, config = { it.copy(maxSteps = 3) })
        val r = loop.run(listOf(Message.user("go")))
        assertEquals(FinishReason.MAX_STEPS, r.reason)
        assertEquals(3, r.steps)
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
}
