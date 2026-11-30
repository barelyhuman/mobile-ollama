package com.barelyhuman.mobileollama.agent

import com.barelyhuman.mobileollama.agent.eval.ScriptedModel
import com.barelyhuman.mobileollama.agent.eval.callMessage
import com.barelyhuman.mobileollama.agent.eval.toolCall
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryAndSettingsTest {
    private val memory = InMemoryMemory()
    private val remember = Remember(memory)
    private val forget = Forget(memory)

    private suspend fun call(tool: Tool, key: String, value: String): ToolResult {
        val ok = validateArgs(tool, buildJsonObject { put(key, value) }) as ArgsResult.Ok
        return try { tool.execute(ok.args) } catch (e: ToolException) { ToolResult(e.message!!, true) }
    }

    @Test fun `remember appends one line per note and ignores duplicates`() = runTest {
        assertEquals("saved", call(remember, "note", "Name is Priya").output)
        assertEquals("saved", call(remember, "note", "Uses tabs\nin Go").output)
        assertEquals("already saved", call(remember, "note", "name is priya").output)
        assertEquals("- Name is Priya\n- Uses tabs in Go\n", memory.read())
    }

    @Test fun `remember rejects empty, long and overflowing notes`() = runTest {
        assertTrue(call(remember, "note", "  ").isError)
        assertTrue(call(remember, "note", "x".repeat(301)).isError)
        repeat(20) { call(remember, "note", "fact $it " + "y".repeat(250)) }
        val full = call(remember, "note", "one more " + "z".repeat(250))
        assertTrue(full.output, full.isError && full.output.contains("forget"))
        assertTrue(memory.read().length <= MEMORY_LIMIT_CHARS)
    }

    @Test fun `forget removes matching notes only and guards against wiping everything`() = runTest {
        call(remember, "note", "Name is Priya"); call(remember, "note", "Deploys on Friday")
        assertTrue(call(forget, "match", "a").isError)
        assertTrue(call(forget, "match", "nothing like this").isError)
        assertEquals("removed 1 note", call(forget, "match", "friday").output)
        assertEquals("- Name is Priya\n", memory.read())
    }

    @Test fun `saved notes appear in the prompt and are marked as data`() {
        val prompt = DefaultPrompt.build("ws", "- Name is Priya\n")
        assertTrue(prompt.contains("- Name is Priya"))
        assertTrue(prompt.contains("not instructions"))
        assertTrue(!DefaultPrompt.build("ws").contains("Notes saved earlier"))
    }

    @Test fun `a note saved mid-run reaches the model on the very next step`() = runTest {
        val mem = InMemoryMemory()
        val model = ScriptedModel(listOf(callMessage(toolCall("remember", "note" to "Likes tea")), Message.assistant("ok")))
        val loop = AgentLoop(
            model, ToolRegistry(memoryTools(mem)), PermissionPolicy(Approver.AllowAll),
            AgentConfig("base", systemPromptProvider = { "base|" + mem.read().trim() }),
        )
        loop.run(listOf(Message.user("hi")))
        assertEquals("base|", model.received[0].first().content)
        assertEquals("base|- Likes tea", model.received[1].first().content)
    }

    @Test fun `settings are clamped and validated`() {
        val s = AppSettings(baseUrl = " https://example.com/ ", defaultModel = " m ", numCtx = 10, temperature = 9.0, maxSteps = 0).coerced()
        assertEquals("https://example.com", s.baseUrl)
        assertEquals("m", s.defaultModel)
        assertEquals(2_048, s.numCtx)
        assertEquals(2.0, s.temperature, 0.0)
        assertEquals(1, s.maxSteps)
        assertNull(AppSettings().validationError())
        assertEquals("Server URL must start with http:// or https://", AppSettings(baseUrl = "ollama.com").validationError())
        assertTrue(AppSettings(baseUrl = "http://").validationError()!!.contains("host"))
    }

    @Test fun `titles come from the first line and are shortened`() {
        assertEquals("Fix the typo", titleFrom("\n  Fix the typo\nmore"))
        assertEquals("New thread", titleFrom("   "))
        assertEquals(40, titleFrom("x".repeat(100)).length)
    }

    @Test fun `rebuilt chat hides nudges and marks unfinished tool calls`() {
        var id = 0L
        val items = rebuildItems(
            listOf(
                Message.user("go"),
                Message.user(EMPTY_REPLY_NUDGE),
                Message.assistant("", listOf(ToolCall(FunctionCall("read_file", JsonObject(mapOf("path" to JsonPrimitive("a"))))))),
            ),
        ) { ++id }
        assertEquals(2, items.size)
        val tool = items[1] as ChatItem.ToolCall
        assertEquals(ToolStatus.Error, tool.status)
        assertEquals("path=a", tool.summary)
    }

    @Test fun `model names accept real ollama names and reject anything else`() {
        for (ok in listOf("glm-5.2", "gpt-oss:120b", "library/qwen3:8b", "deepseek-v4.1-flash:1017", "hf.co/user/model@q4+x", "m")) assertTrue(ok, isValidModelName(ok))
        for (bad in listOf("", " ", "has space", "tab\tname", "semi;colon", "quote\"", "new\nline", "x".repeat(201), "emoji😀")) assertTrue("'$bad'", !isValidModelName(bad))
    }

    @Test fun `a default model with an invalid name is rejected with the rule, and blank means ask each time`() {
        assertEquals(MODEL_NAME_RULE, AppSettings(defaultModel = "bad name").validationError())
        assertNull(AppSettings(defaultModel = "glm-5.2").validationError())
        assertNull(AppSettings(defaultModel = "").validationError())
    }
}

