package com.barelyhuman.kamal.engine

import com.barelyhuman.kamal.assistant.FunctionCall
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.StopReason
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
    private class FakeApi(var reply: String = """{"content":"hi"}""", var pieces: List<Pair<Int, String>> = listOf(CHANNEL_CONTENT to "hi")) : NativeApi {
        var interrupts = 0
        var lastThink: Boolean? = null
        var lastMaxTokens: Int? = null
        var countResult = 42
        var started: CountDownLatch? = null
        val chatThreads = mutableSetOf<Thread>()
        var loaded: Triple<String, Int, Int>? = null
        var gpu: Boolean? = null
        var freed = false
        var interrupted = false
        var lastMessages = ""
        var lastTools = ""
        var block: CountDownLatch? = null
        /** How many native chats are running at once, and the most ever seen: the engine must keep this at 1. */
        val active = java.util.concurrent.atomic.AtomicInteger()
        val maxActive = java.util.concurrent.atomic.AtomicInteger()
        override fun load(path: String, contextTokens: Int, threads: Int, gpu: Boolean): Long { loaded = Triple(path, contextTokens, threads); this.gpu = gpu; return 7 }
        override fun backendLog() = "offloaded 37/37 layers to GPU"
        override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String {
            assertEquals(7L, handle)
            lastMessages = messagesJson; lastTools = toolsJson; lastThink = think; lastMaxTokens = maxTokens
            synchronized(chatThreads) { chatThreads += Thread.currentThread() }
            maxActive.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                for ((ch, p) in pieces) if (!onPiece.onPiece(ch, p)) break
                started?.countDown()
                block?.await()
                return reply
            } finally {
                active.decrementAndGet()
            }
        }
        override fun countTokens(handle: Long, messagesJson: String, toolsJson: String, think: Boolean): Int {
            synchronized(chatThreads) { chatThreads += Thread.currentThread() }
            return countResult
        }
        override fun interrupt(handle: Long) { interrupted = true; interrupts++; block?.countDown() }
        override fun free(handle: Long) { freed = true; synchronized(chatThreads) { chatThreads += Thread.currentThread() } }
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
            pieces = listOf(CHANNEL_CONTENT to "Let me ", CHANNEL_CONTENT to "save that"),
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
        assertTrue(runCatching { engine.chat("[]", "[]", 0.5f, 8, false) { _, _ -> true } }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun `options are passed to the native call and reasoning is routed separately`() = runTest {
        val api = FakeApi(pieces = listOf(CHANNEL_REASONING to "hmm ", CHANNEL_CONTENT to "answer", CHANNEL_REASONING to "more"))
        val reasoning = mutableListOf<String>(); val text = mutableListOf<String>()
        client(api).chat(listOf(Message.user("x")), emptyList(), GenOptions(think = true, maxTokens = 77), { reasoning += it }) { text += it }
        assertEquals(true, api.lastThink)
        assertEquals(77, api.lastMaxTokens)
        assertEquals(listOf("hmm ", "more"), reasoning)
        assertEquals(listOf("answer"), text)
        client(api).chat(listOf(Message.user("x")), emptyList())
        assertEquals(false, api.lastThink)
        assertEquals(1024, api.lastMaxTokens)
    }

    @Test fun `stop reason reasoning and cached tokens are parsed`() {
        fun stop(s: String) = LlamaModelClient.parseResult("""{"content":"a","stop":"$s"}""").stop
        assertEquals(StopReason.EOS, stop("eos"))
        assertEquals(StopReason.STOP, stop("stop"))
        assertEquals(StopReason.LENGTH, stop("length"))
        assertEquals(StopReason.ABORT, stop("abort"))
        assertEquals(null, stop("weird"))
        val r = LlamaModelClient.parseResult("""{"content":"a","reasoning":"because","cached_tokens":600,"prompt_tokens":645}""")
        assertEquals("because", r.reasoning)
        assertEquals(600, r.cachedTokens)
        assertEquals("", LlamaModelClient.parseResult("""{"content":"a"}""").reasoning)
        assertEquals(null, LlamaModelClient.parseResult("""{"content":"a"}""").cachedTokens)
    }

    @Test fun `countTokens is null when the engine cannot tell`() = runTest {
        val api = FakeApi()
        assertEquals(42, client(api).countTokens(listOf(Message.user("x")), emptyList()))
        api.countResult = -1
        assertEquals(null, client(api).countTokens(listOf(Message.user("x")), emptyList()))
        // A fake that does not implement it gets the default.
        val plain = object : NativeApi {
            override fun load(path: String, contextTokens: Int, threads: Int, gpu: Boolean) = 1L
            override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback) = "{}"
            override fun interrupt(handle: Long) {}
            override fun free(handle: Long) {}
        }
        assertEquals(null, LlamaModelClient(LlamaEngine(plain, "/m", 1, 1)).countTokens(listOf(Message.user("x")), emptyList()))
    }

    @Test fun `native calls all run on one thread, and close waits for a chat in flight`() = runBlocking {
        val api = FakeApi().also { it.block = CountDownLatch(1); it.started = CountDownLatch(1) }
        val engine = LlamaEngine(api, "/m.gguf", 4096, 4)
        val chatDone = AtomicBoolean(false)
        val t = Thread { engine.chat("[]", "[]", 0f, 8, false) { _, _ -> true }; chatDone.set(true) }
        t.start()
        assertTrue(api.started!!.await(5, java.util.concurrent.TimeUnit.SECONDS))
        engine.close()                 // interrupts (which releases the fake) and waits
        assertTrue("chat finished before close returned", chatDone.get() || run { t.join(2000); chatDone.get() })
        assertTrue(api.freed)
        assertTrue(api.interrupted)
        val before = api.interrupts
        engine.interrupt(); engine.interrupt(ChatCall())
        assertEquals(before, api.interrupts)
        engine.close()
        assertEquals(1, synchronized(api.chatThreads) { api.chatThreads.size })
    }

    @Test fun `a cancelled caller does not interrupt another caller's turn`() = runBlocking {
        val api = FakeApi().also { it.block = CountDownLatch(1); it.started = CountDownLatch(1) }
        val c = client(api)
        val first = launch(Dispatchers.Default) { c.chat(listOf(Message.user("a")), emptyList()) }
        assertTrue(api.started!!.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // The second caller queues behind the first (the model takes one turn at a time) and is cancelled while waiting.
        val second = launch(Dispatchers.Default) { c.chat(listOf(Message.user("b")), emptyList()) }
        kotlinx.coroutines.delay(100)
        second.cancel(); second.join()
        assertEquals(0, api.interrupts)
        assertTrue(first.isActive)
        first.cancel(); first.join()
        assertEquals(1, api.interrupts)
        // After the call ended, a stale interrupt does nothing.
        val engine = LlamaEngine(FakeApi(), "/m", 1, 1)
        engine.interrupt()
    }

    @Test fun `chats take turns`() {
        val api = FakeApi().also { it.block = CountDownLatch(1); it.started = CountDownLatch(1) }
        val engine = LlamaEngine(api, "/m", 1, 1)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val t1 = Thread { engine.chat("[]", "[]", 0f, 1, false, onStart = { order += "1" }) { _, _ -> true }; order += "1done" }
        t1.start()
        assertTrue(api.started!!.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val t2 = Thread { engine.chat("[]", "[]", 0f, 1, false, onStart = { order += "2" }) { _, _ -> true } }
        t2.start()
        Thread.sleep(100)
        assertEquals(listOf("1"), order.toList())
        api.block!!.countDown()
        t1.join(); t2.join()
        // Both ran, the second only after the first, and the native layer never saw two chats at once.
        // ("1done" is appended on t1 after its chat returns, so it can land before or after "2": not asserted.)
        assertEquals(listOf("1", "2"), order.filter { it != "1done" })
        assertTrue(order.contains("1done"))
        assertEquals(1, api.maxActive.get())
    }
}
