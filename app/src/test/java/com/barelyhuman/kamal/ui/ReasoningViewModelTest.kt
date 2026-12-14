package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.CONTINUE_PROMPT
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.ModelReply
import com.barelyhuman.kamal.assistant.StopReason
import com.barelyhuman.kamal.assistant.THINKING_LIMIT_MESSAGE
import com.barelyhuman.kamal.assistant.eval.ScriptedModel
import com.barelyhuman.kamal.assistant.thread.FileThreadStore
import com.barelyhuman.kamal.assistant.thread.RunState
import com.barelyhuman.kamal.data.AppLog
import com.barelyhuman.kamal.data.GpuGuard
import com.barelyhuman.kamal.data.InMemorySecretStore
import com.barelyhuman.kamal.data.InMemorySettingsStore
import com.barelyhuman.kamal.models.Downloader
import com.barelyhuman.kamal.models.HuggingFaceClient
import com.barelyhuman.kamal.models.ModelStore
import com.barelyhuman.kamal.models.Recommended
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** Think, reasoning, truncated replies and suggested downloads, through the view model with a scripted model. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReasoningViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class Loaded(private val model: ModelClient) : LoadedModel, ModelClient by model {
        override fun close() {}
    }

    private lateinit var store: ModelStore
    private lateinit var threads: FileThreadStore
    private lateinit var log: AppLog
    private var now = 0L

    private fun deps(model: ModelClient, hub: HuggingFaceClient? = null, think: Boolean = false): AppDeps {
        store = ModelStore(tmp.newFolder("models"))
        threads = FileThreadStore(tmp.newFolder("threads"))
        log = AppLog(File(tmp.root, "app.log"))
        File(store.dir, "m.gguf").writeText("gguf")
        return AppDeps(
            threads = threads, settings = InMemorySettingsStore(com.barelyhuman.kamal.assistant.AppSettings(thinkByDefault = think, numCtx = 2_048)),
            secrets = InMemorySecretStore(), store = store,
            hub = { hub ?: HuggingFaceClient(token = { it }) },
            downloader = { Downloader(it, maxRetries = 1, backoffMs = { 0 }) },
            gpuGuard = GpuGuard(File(tmp.root, "gpu-guard")),
            loadModel = { _, _, _ -> Loaded(model) },
            totalRamBytes = { 8_000_000_000 },
            log = log,
        )
    }

    private fun vm(d: AppDeps) = AppViewModel(d, runDispatcher = dispatcher, ioDispatcher = dispatcher, clock = { now })

    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "timed out waiting" }
            Thread.sleep(10)
        }
    }

    private fun assistants(v: AppViewModel) = v.state.value.chat!!.items.filterIsInstance<ChatItem.Assistant>()

    // --- think flag ---

    @Test fun `think comes from the app default until the thread decides`() {
        val model = ScriptedModel(listOf(Message.assistant("a"), Message.assistant("b")))
        val v = vm(deps(model, think = true))
        v.newThread()
        assertTrue(v.state.value.chat!!.think)
        v.send("one")
        v.setThink(false)
        v.send("two")
        assertEquals(listOf(true, false), model.optionsSeen.map { it.think })
        assertEquals(listOf(1024, 1024), model.optionsSeen.map { it.maxTokens })
    }

    @Test fun `the think choice is saved with the thread and restored when it is opened again`() {
        val v = vm(deps(ScriptedModel(listOf(Message.assistant("a")))))
        v.newThread()
        val id = v.state.value.chat!!.threadId
        assertFalse(v.state.value.chat!!.think)
        assertNull(threads.meta(id)!!.think)
        v.setThink(true)
        assertEquals(true, threads.meta(id)!!.think)
        assertTrue(v.state.value.chat!!.think)
        v.closeChat()
        v.openThread(id)
        assertTrue(v.state.value.chat!!.think)
    }

    // --- reasoning ---

    @Test fun `reasoning streams into a thinking card, then the answer ends the thought`() {
        lateinit var v: AppViewModel
        val seen = mutableListOf<ChatItem.Assistant>()
        val model = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                now = 1_000; onReasoning("hmm ")
                seen += assistants(v).last()
                assertEquals(RunPhase.Writing(null), v.state.value.chat!!.phase)
                now = 1_100; onReasoning("more")
                seen += assistants(v).last()
                now = 5_000; onText("Answer")
                seen += assistants(v).last()
                return ModelReply(Message.assistant("Answer"), reasoning = "hmm more, final")
            }
        }
        v = vm(deps(model, think = true))
        v.newThread()
        v.send("why?")
        assertEquals(ChatItem.Assistant(seen[0].id, "", "hmm ", thinking = true), seen[0])
        assertEquals("hmm more", seen[1].reasoning)
        assertTrue(seen[1].thinking)
        assertFalse(seen[2].thinking)
        assertEquals(4_000L, seen[2].thoughtMs)
        assertEquals("Answer", seen[2].text)

        val done = assistants(v).single()
        assertEquals("Answer", done.text)
        assertEquals("hmm more, final", done.reasoning) // the final message's reasoning replaces what streamed
        assertFalse(done.thinking)
        assertEquals("hmm more, final", threads.messages(v.state.value.chat!!.threadId).last().reasoning)
    }

    @Test fun `a reply that is only reasoning is kept, and says it ran out of room`() {
        val model = ScriptedModel(listOf(ModelReply(Message.assistant(""), reasoning = "thinking and thinking", stop = StopReason.LENGTH)))
        val v = vm(deps(model, think = true))
        v.newThread()
        v.send("hard one")
        val kept = assistants(v).single()
        assertEquals("", kept.text)
        assertEquals("thinking and thinking", kept.reasoning)
        assertFalse(kept.thinking)
        assertEquals(THINKING_LIMIT_MESSAGE, v.state.value.error)
        // The run itself went fine: the thread is not marked failed.
        assertEquals(RunState.Idle, threads.meta(v.state.value.chat!!.threadId)!!.runState)
        assertFalse(v.state.value.chat!!.truncated)
    }

    // --- truncated replies ---

    @Test fun `a reply cut off at the limit offers Continue, which sends a hidden prompt`() {
        val model = ScriptedModel(listOf(
            ModelReply(Message.assistant("first half"), stop = StopReason.LENGTH),
            Message.assistant(" second half").let { ModelReply(it) },
        ))
        val v = vm(deps(model))
        v.newThread()
        val id = v.state.value.chat!!.threadId
        v.send("tell me a lot")
        assertTrue(v.state.value.chat!!.truncated)
        assertNull(v.state.value.error)
        assertEquals(RunState.Idle, threads.meta(id)!!.runState)
        assertEquals(true, threads.messages(id).last().truncated)

        // Reopened later, the offer is still there.
        v.closeChat(); v.openThread(id)
        assertTrue(v.state.value.chat!!.truncated)

        v.continueReply()
        assertFalse(v.state.value.chat!!.truncated)
        val items = v.state.value.chat!!.items
        assertEquals(listOf("tell me a lot"), items.filterIsInstance<ChatItem.User>().map { it.text })
        assertEquals(listOf("first half", " second half"), items.filterIsInstance<ChatItem.Assistant>().map { it.text })
        assertEquals(CONTINUE_PROMPT, threads.messages(id).filter { it.role == "user" }.last().content)
        assertEquals(CONTINUE_PROMPT, model.received.last().last { it.role == "user" }.content)
    }

    // --- logging ---

    @Test fun `cached prompt tokens are in the reply log line`() {
        val model = ScriptedModel(listOf(ModelReply(Message.assistant("hi"), promptTokens = 120, completionTokens = 20, promptMs = 500, genMs = 2_000, cachedTokens = 96)))
        val v = vm(deps(model))
        v.newThread()
        v.send("hello")
        val text = v.logText("h")
        assertTrue(text, text.contains("read 120 tokens in 0.5s, wrote 20 in 2.0s (10.0 tok/s), 96 cached"))
    }

    // --- suggested downloads ---

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    @Test fun `a suggested model is downloaded with the size and checksum the hub says now`() {
        MockWebServer().use { server ->
            val data = ByteArray(50_000) { (it % 89).toByte() }
            val tree = """[{"type":"file","path":"m-Q4_K_M.gguf","size":${data.size},"lfs":{"oid":"${sha(data)}","size":${data.size}}}]"""
            server.enqueue(MockResponse().setBody(tree))
            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            val v = vm(deps(ScriptedModel(emptyList<Message>()), hub = HuggingFaceClient(base = server.url("/"))))
            // The built-in numbers are out of date: only the fetched ones can make this download verify.
            v.downloadRecommended(Recommended("Test", "owner/repo", "m-Q4_K_M.gguf", 1_234, "0".repeat(64), 0))
            await { v.state.value.installed.any { it.fileName == "owner__repo__m-Q4_K_M.gguf" } }
            assertTrue(v.state.value.models.downloads.isEmpty())
            assertEquals("/api/models/owner/repo/tree/main?recursive=true", server.takeRequest().path)
        }
    }

    @Test fun `a suggested model falls back to the built-in checksum when the hub cannot be asked`() {
        MockWebServer().use { server ->
            val data = ByteArray(50_000) { (it % 83).toByte() }
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            val v = vm(deps(ScriptedModel(emptyList<Message>()), hub = HuggingFaceClient(base = server.url("/"))))
            v.downloadRecommended(Recommended("Test", "owner/repo", "m-Q4_K_M.gguf", data.size.toLong(), sha(data), 0))
            await { v.state.value.installed.any { it.fileName == "owner__repo__m-Q4_K_M.gguf" } }
            assertTrue(v.logText("h").contains("using the built-in size and checksum"))
        }
    }
}
