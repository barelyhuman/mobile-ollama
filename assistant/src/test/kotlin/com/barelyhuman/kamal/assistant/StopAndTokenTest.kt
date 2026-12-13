package com.barelyhuman.kamal.assistant

import com.barelyhuman.kamal.assistant.eval.ScriptedModel
import com.barelyhuman.kamal.assistant.eval.callMessage
import com.barelyhuman.kamal.assistant.eval.toolCall
import com.barelyhuman.kamal.assistant.thread.FileThreadStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StopAndTokenTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun loop(model: ModelClient, config: (AgentConfig) -> AgentConfig = { it }) = AgentLoop(
        model,
        ToolRegistry(memoryTools(InMemoryMemory())),
        PermissionPolicy(Approver.AllowAll, alwaysAllow = { true }),
        config(AgentConfig("sys")),
    )

    @Test fun `thinking that hits the cap finishes without nudging`() = runTest {
        val model = ScriptedModel(listOf(ModelReply(Message.assistant(""), stop = StopReason.LENGTH, reasoning = "hmm ".repeat(10))))
        val events = mutableListOf<AgentEvent>()
        val r = loop(model) { it.copy(think = true, maxTokens = 256) }.run(listOf(Message.user("hi"))) { events += it }
        assertEquals(FinishReason.THINKING_LIMIT, r.reason)
        assertEquals(THINKING_LIMIT_MESSAGE, r.error)
        assertEquals(1, model.received.size)
        assertEquals(GenOptions(true, 256), model.optionsSeen.single())
        val last = r.messages.last()
        assertEquals("hmm ".repeat(10), last.reasoning)
        assertTrue(events.any { it is AgentEvent.ReasoningDelta })
    }

    @Test fun `a cut off answer is kept and marked truncated`() = runTest {
        val model = ScriptedModel(listOf(ModelReply(Message.assistant("The answer is lon"), stop = StopReason.LENGTH)))
        val r = loop(model).run(listOf(Message.user("hi")))
        assertEquals(FinishReason.TRUNCATED, r.reason)
        assertNull(r.error)
        assertEquals(true, r.messages.last().truncated)
        assertEquals("The answer is lon", r.messages.last().content)
    }

    @Test fun `a tool call at the cap still goes through validation`() = runTest {
        val model = ScriptedModel(listOf(
            ModelReply(callMessage(toolCall("remember", "note" to "x")), stop = StopReason.LENGTH),
            ModelReply(Message.assistant("ok")),
        ))
        val r = loop(model).run(listOf(Message.user("hi")))
        assertEquals(FinishReason.COMPLETED, r.reason)
    }

    @Test fun `reasoning is stored capped, usage carries cache hits and reasoning is never sent back`() = runTest {
        val model = ScriptedModel(listOf(
            ModelReply(callMessage(toolCall("remember", "note" to "x")), reasoning = "r".repeat(9_000), cachedTokens = 7),
            ModelReply(Message.assistant("done")),
        ))
        val events = mutableListOf<AgentEvent>()
        val r = loop(model).run(listOf(Message.user("hi"))) { events += it }
        assertEquals(8_000, r.messages.first { it.role == "assistant" }.reasoning!!.length)
        assertEquals(7, events.filterIsInstance<AgentEvent.Usage>().first().cachedTokens)
        assertTrue(model.received.last().all { it.reasoning == null })
    }

    @Test fun `continue prompt and reasoning-only replies in rebuildItems`() {
        var id = 0L
        val items = rebuildItems(listOf(
            Message.user("q"), Message("assistant", "", reasoning = "thinking", thoughtMs = 5),
            Message.user(CONTINUE_PROMPT), Message.assistant("part two"),
        )) { id++ }
        assertEquals(3, items.size)
        val a = items[1] as ChatItem.Assistant
        assertEquals("thinking", a.reasoning)
        assertEquals(5L, a.thoughtMs)
    }

    @Test fun `old messages without the new fields still load`() {
        val m = AgentJson.decodeFromString<Message>("""{"role":"assistant","content":"hi"}""")
        assertNull(m.reasoning)
        assertNull(m.truncated)
    }

    // 1 token per 4 chars, tool schemas included.
    private val counter: (List<Message>, List<kotlinx.serialization.json.JsonObject>) -> Int =
        { ms, specs -> ms.sumOf { it.size() } / 4 + specs.sumOf { it.toString().length } / 4 }

    @Test fun `token budget trims to 70 percent and the trimmed prefix stays stable`() = runTest {
        val replies = List(8) { ModelReply(Message.assistant("answer $it ".padEnd(400, '.'))) }
        val model = ScriptedModel(replies, counter)
        // budget = 1000 - 100 - 64 = 836 tokens
        val l = loop(model) { it.copy(contextTokens = 1_000, maxTokens = 100) }
        val budget = 836
        var history = emptyList<Message>()
        for (i in 0 until 8) {
            val r = l.run(history + Message.user("question $i ".padEnd(400, '?')))
            history = r.messages.filter { it.role != "system" }
        }
        for (sent in model.received) assertTrue(counter(sent, ToolRegistry(memoryTools(InMemoryMemory())).specs()) <= budget)
        assertTrue(model.received.last().any { it.content.startsWith("question 7") })
        assertEquals(16, history.size)
    }

    @Test fun `within one run a trim is reapplied identically on the next step`() = runTest {
        val registry = ToolRegistry(memoryTools(InMemoryMemory()))
        val model = ScriptedModel(emptyList<ModelReply>(), counter)
        val l = AgentLoop(model, registry, PermissionPolicy(Approver.AllowAll, alwaysAllow = { true }), AgentConfig("sys", contextTokens = 700, maxTokens = 100))
        val state = AgentLoop.TrimState()
        val transcript = mutableListOf(Message.system("sys"))
        for (i in 0 until 6) { transcript += Message.user("q$i ".padEnd(400, '?')); transcript += Message.assistant("a$i ".padEnd(400, '.')) }
        val first = l.trimForContext(transcript, state)
        assertTrue(first.size < transcript.size)
        transcript += Message.user("next ".padEnd(100, '?'))
        val second = l.trimForContext(transcript, state)
        assertEquals(first, second.take(first.size)) // same prefix, so the KV cache stays valid
    }

    @Test fun `estimates are used when the model cannot count`() = runTest {
        val model = ScriptedModel(emptyList<ModelReply>()) // no counter
        val l = AgentLoop(model, ToolRegistry(memoryTools(InMemoryMemory())), PermissionPolicy(Approver.AllowAll, alwaysAllow = { true }), AgentConfig("sys", contextTokens = 600, maxTokens = 100))
        val msgs = listOf(Message.system("sys")) + (0 until 6).flatMap { listOf(Message.user("q$it ".padEnd(300, '?')), Message.assistant("a$it ".padEnd(300, '.'))) }
        val out = l.trimForContext(msgs)
        assertTrue(out.size < msgs.size)
        assertTrue(out.last().content.startsWith("a5"))
    }

    @Test fun `per thread think is stored and cleared`() {
        val s = FileThreadStore(File(tmp.root, "t"))
        val t = s.create("m")
        assertNull(s.meta(t.id)!!.think)
        s.setThink(t.id, true)
        assertEquals(true, s.meta(t.id)!!.think)
        s.setThink(t.id, null)
        assertNull(s.meta(t.id)!!.think)
        assertEquals(false, AppSettings().thinkByDefault)
    }
}
