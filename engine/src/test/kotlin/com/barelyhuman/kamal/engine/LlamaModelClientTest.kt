package com.barelyhuman.kamal.engine

import com.barelyhuman.kamal.assistant.FunctionCall
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class LlamaModelClientTest {
    private class FakeApi(var reply: String = """{"content":"hi"}""", var pieces: List<String> = listOf("hi")) : NativeApi {
        var loaded: Triple<String, Int, Int>? = null
        var gpu: Boolean? = null
        var freed = false
        var interrupted = false
        var lastMessages = ""
        var lastTools = ""
        var block: CountDownLatch? = null
        override fun load(path: String, contextTokens: Int, threads: Int, gpu: Boolean): Long { loaded = Triple(path, contextTokens, threads); this.gpu = gpu; return 7 }
        override fun backendLog() = "offloaded 37/37 layers to GPU"
        override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String {
            assertEquals(7L, handle)
            lastMessages = messagesJson; lastTools = toolsJson
            for (p in pieces) if (!onPiece.onPiece(p)) break
            block?.await()
            return reply
        }
        override fun interrupt(handle: Long) { interrupted = true; block?.countDown() }
        override fun free(handle: Long) { freed = true }
    }

    private fun client(api: FakeApi) = LlamaModelClient(LlamaEngine(api, "/m.gguf", 4096, 4))

    @Test fun `messages are sent in the OpenAI shape with tool calls and results`() = runTest {
        val api = FakeApi()
        val call = ToolCall(FunctionCall("web_search", buildJsonObject { put("query", "x") }))
        client(api).chat(
            listOf(Message.system("sys"), Message.user("hi"), Message.assistant("", listOf(call)), Message.tool("web_search", "result")),
            listOf(buildJsonObject { put("type", "function") }),
        )
        val sent = Json.parseToJsonElement(api.lastMessages).jsonArray
        assertEquals(listOf("system", "user", "assistant", "tool"), sent.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        val fn = sent[2].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject
        assertEquals("web_search", fn["name"]!!.jsonPrimitive.content)
        assertEquals("""{"query":"x"}""", fn["arguments"]!!.jsonPrimitive.content)
        assertEquals("web_search", sent[3].jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(1, Json.parseToJsonElement(api.lastTools).jsonArray.size)
    }

    @Test fun `text streams to the caller and the reply carries tool calls with object arguments`() = runTest {
        val api = FakeApi(
            reply = """{"content":"","tool_calls":[{"id":"1","name":"remember","arguments":"{\"note\":\"likes tea\"}"}],"prompt_tokens":12,"completion_tokens":5,"prompt_ms":1500,"gen_ms":2500}""",
            pieces = listOf("Let me ", "save that"),
        )
        val seen = mutableListOf<String>()
        val reply = client(api).chat(listOf(Message.user("remember tea")), emptyList()) { seen += it }
        assertEquals(listOf("Let me ", "save that"), seen)
        val call = reply.message.toolCalls!!.single()
        assertEquals("remember", call.function.name)
        assertEquals("likes tea", call.function.arguments.jsonObject["note"]!!.jsonPrimitive.content)
        assertEquals(12, reply.promptTokens)
        assertEquals(5, reply.completionTokens)
        assertEquals(1500L, reply.promptMs)
        assertEquals(2500L, reply.genMs)
    }

    @Test fun `an engine error becomes an IOException the loop reports`() = runTest {
        val e = runCatching { client(FakeApi(reply = """{"error":"out of memory"}""")).chat(listOf(Message.user("x")), emptyList()) }.exceptionOrNull()
        assertTrue(e is IOException && e.message == "out of memory")
        val garbage = runCatching { client(FakeApi(reply = "not json")).chat(listOf(Message.user("x")), emptyList()) }.exceptionOrNull()
        assertTrue(garbage is IOException)
    }

    @Test fun `cancelling the coroutine interrupts generation`() = runBlocking {
        val api = FakeApi().also { it.block = CountDownLatch(1) }
        val c = client(api)
        val job = launch(Dispatchers.Default) { c.chat(listOf(Message.user("x")), emptyList()) }
        while (api.lastMessages.isEmpty()) kotlinx.coroutines.delay(5)
        job.cancel()
        job.join()
        assertTrue(api.interrupted)
    }

    @Test fun `closing frees the native model once`() {
        val api = FakeApi()
        val engine = LlamaEngine(api, "/m.gguf", 4096, 4, gpu = true)
        assertEquals(Triple("/m.gguf", 4096, 4), api.loaded)
        assertEquals(true, api.gpu)
        assertEquals("offloaded 37/37 layers to GPU", engine.backendLog)
        engine.close(); engine.close()
        assertTrue(api.freed)
        assertTrue(runCatching { engine.chat("[]", "[]", 0.5f, 8, false) { true } }.exceptionOrNull() is IllegalStateException)
    }
}
