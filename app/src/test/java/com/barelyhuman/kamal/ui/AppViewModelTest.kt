package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.ModelReply
import com.barelyhuman.kamal.assistant.eval.ScriptedModel
import com.barelyhuman.kamal.assistant.eval.callMessage
import com.barelyhuman.kamal.assistant.eval.toolCall
import com.barelyhuman.kamal.assistant.thread.FileThreadStore
import com.barelyhuman.kamal.assistant.thread.RunState
import com.barelyhuman.kamal.data.GpuGuard
import com.barelyhuman.kamal.data.InMemorySecretStore
import com.barelyhuman.kamal.data.KillSwitch
import com.barelyhuman.kamal.data.InMemorySettingsStore
import com.barelyhuman.kamal.models.Downloader
import com.barelyhuman.kamal.models.HfFile
import com.barelyhuman.kamal.models.LocalModel
import com.barelyhuman.kamal.models.HuggingFaceClient
import com.barelyhuman.kamal.models.ModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class Loaded(private val model: ModelClient) : LoadedModel, ModelClient by model {
        var closed = false
        override fun close() { closed = true }
    }

    private lateinit var store: ModelStore
    private lateinit var threads: FileThreadStore
    private val loaded = mutableListOf<Loaded>()
    private val gpuRequests = mutableListOf<Boolean>()
    private var gpuLoadFails = false
    private lateinit var guard: GpuGuard

    private fun deps(model: () -> ModelClient = { ScriptedModel(listOf(Message.assistant("ok"))) }, hub: HuggingFaceClient? = null): AppDeps {
        store = ModelStore(tmp.newFolder("models"))
        threads = FileThreadStore(tmp.newFolder("threads"))
        return AppDeps(
            threads = threads, settings = InMemorySettingsStore(), secrets = InMemorySecretStore(), store = store,
            hub = { hub ?: HuggingFaceClient(token = { it }) },
            downloader = { Downloader(it, maxRetries = 2, backoffMs = { 0 }) },
            gpuGuard = GpuGuard(File(tmp.root, "gpu-guard")).also { guard = it },
            loadModel = { _, _, gpu ->
                gpuRequests += gpu
                if (gpu && gpuLoadFails) throw java.io.IOException("no usable GPU driver")
                Loaded(model()).also { loaded += it }
            },
            totalRamBytes = { 8_000_000_000 },
        )
    }

    private fun vm(d: AppDeps) = AppViewModel(d, runDispatcher = dispatcher, ioDispatcher = dispatcher)

    /** Downloads really run on an I/O thread, so wait (in real time) for their outcome. */
    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "timed out waiting" }
            Thread.sleep(10)
        }
    }

    private fun install(name: String = "m.gguf") { File(store.dir, name).writeText("gguf") }

    @Test fun `starting a thread with no model sends you to download one`() {
        val v = vm(deps())
        v.newThread()
        assertEquals(Screen.Models, v.state.value.screen)
        assertEquals("Download a model to start chatting.", v.state.value.error)
        assertTrue(threads.list().isEmpty())
    }

    @Test fun `a thread uses the default model, else the first installed`() {
        val d = deps(); install("a.gguf"); install("b.gguf")
        d.settings.save(d.settings.load().copy(defaultModel = "b.gguf"))
        val v = vm(d)
        v.newThread()
        assertEquals("b.gguf", v.state.value.chat!!.model)
        assertEquals(Screen.Chat, v.state.value.screen)
    }

    @Test fun `helper and add-on files are not picked as a chat model`() {
        val d = deps()
        install("owner__repo__mtp-Qwen4-35B-A3B-Q6_K.gguf"); install("owner__repo__mmproj-F16.gguf")
        val v = vm(d)
        v.newThread()
        assertEquals(Screen.Models, v.state.value.screen)
        assertTrue(v.state.value.error!!.contains("None of the downloaded files is a chat model"))
        assertTrue(threads.list().isEmpty())

        install("owner__repo__Qwen3-4B-Q4_K_M.gguf")
        v.newThread()
        assertEquals("owner__repo__Qwen3-4B-Q4_K_M.gguf", v.state.value.chat!!.model)
    }

    @Test fun `the speed of a reply is shown and cleared by the next message`() {
        val timed = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit) =
                ModelReply(Message.assistant("hi"), promptTokens = 100, completionTokens = 50, promptMs = 2_000, genMs = 5_000)
        }
        val d = deps(model = { timed }); install()
        val v = vm(d)
        v.newThread()
        v.send("one")
        assertEquals("10.0 tok/s", v.state.value.chat!!.speed)
        v.send("two")
        assertEquals("10.0 tok/s", v.state.value.chat!!.speed) // set again by the second reply
    }

    @Test fun `old cloud machines are listed until dismissed`() {
        var dismissed = false
        val d = deps().let {
            AppDeps(
                threads = it.threads, settings = it.settings, secrets = it.secrets, store = it.store, loadModel = it.loadModel, gpuGuard = it.gpuGuard,
                legacyMachines = { if (dismissed) emptyList() else listOf("DigitalOcean droplet 1 (\"kamal\")") },
                dismissLegacyMachines = { dismissed = true },
            )
        }
        val v = vm(d)
        assertEquals(listOf("DigitalOcean droplet 1 (\"kamal\")"), v.state.value.legacyMachines)
        v.dismissLegacyNotice()
        assertTrue(v.state.value.legacyMachines.isEmpty())
        assertTrue(dismissed)
    }

    @Test fun `a reply is shown, saved, titled, and the thread settles`() {
        val d = deps(model = { ScriptedModel(listOf(Message.assistant("Hello there"))) }); install()
        val v = vm(d)
        v.newThread()
        v.send("Say hello please")
        val chat = v.state.value.chat!!
        assertEquals(listOf("Say hello please", "Hello there"), chat.items.map { (it as? ChatItem.User)?.text ?: (it as ChatItem.Assistant).text })
        assertEquals("Say hello please", chat.title)
        assertEquals(listOf("user", "assistant"), threads.messages(chat.threadId).map { it.role })
        assertEquals(RunState.Idle, threads.meta(chat.threadId)!!.runState)
        assertFalse(v.state.value.running)
        assertTrue("the model is freed after the reply", loaded.single().closed)
        assertNull(v.state.value.error)
    }

    @Test fun `a missing model file is explained and the thread is marked failed`() {
        val v = vm(deps()); install()
        v.newThread()
        File(store.dir, "m.gguf").delete()
        v.send("hi")
        assertTrue(v.state.value.error!!.contains("not on the phone"))
        assertEquals(RunState.Failed, threads.meta(v.state.value.chat!!.threadId)!!.runState)
    }

    @Test fun `a model that fails to load shows why`() {
        val d = AppDeps(
            threads = FileThreadStore(tmp.newFolder("t")), settings = InMemorySettingsStore(), secrets = InMemorySecretStore(),
            store = ModelStore(tmp.newFolder("m")).also { File(it.dir, "m.gguf").writeText("x") },
            loadModel = { _, _, _ -> throw java.io.IOException("out of memory") },
        )
        val v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals("Could not load the model: out of memory", v.state.value.error)
    }

    @Test fun `stop ends a reply that is still being written and frees the model`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val blocking = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                onText("partial")
                gate.await()
                return ModelReply(Message.assistant("never"))
            }
        }
        val d = deps(model = { blocking }); install()
        val v = vm(d)
        v.newThread()
        v.send("go")
        assertTrue(v.state.value.running)
        assertEquals("partial", (v.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        v.stop()
        assertFalse(v.state.value.running)
        assertEquals(RunState.Stopped, threads.meta(v.state.value.chat!!.threadId)!!.runState)
        assertTrue(loaded.single().closed)
    }

    @Test fun `closing the app stops a running reply, records it, and kills the process`() = runTest {
        val originalKill = KillSwitch.kill
        val kills = mutableListOf<String>()
        KillSwitch.kill = { kills += "kill" }
        try {
            val gate = CompletableDeferred<Unit>()
            val blocking = object : ModelClient {
                override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                    onText("working")
                    gate.await()
                    return ModelReply(Message.assistant("never"))
                }
            }
            val d = deps(model = { blocking }); install()
            val v = vm(d)
            v.newThread()
            val id = v.state.value.chat!!.threadId
            v.send("go")
            assertTrue(v.state.value.running)

            KillSwitch.engage("test")

            // Recorded before the kill, because the process would not live to finish the run's own cleanup.
            assertEquals(RunState.Stopped, threads.meta(id)!!.runState)
            assertEquals(listOf("kill"), kills)
            assertFalse(v.state.value.running)
        } finally {
            KillSwitch.kill = originalKill
        }
    }

    @Test fun `remember saves a note and the notes in the chat follow`() {
        val d = deps(model = { ScriptedModel(listOf(callMessage(toolCall("remember", "note" to "Likes green tea")), Message.assistant("Noted."))) }); install()
        val v = vm(d)
        v.newThread()
        v.send("remember I like green tea")
        assertTrue(v.state.value.chat!!.notes, v.state.value.chat!!.notes.contains("Likes green tea"))
        v.clearNotes()
        assertEquals("", v.state.value.chat!!.notes)
    }

    @Test fun `deleting a thread removes it and goes back to the list`() {
        val v = vm(deps()); install()
        v.newThread()
        val id = v.state.value.chat!!.threadId
        v.deleteOpenThread()
        assertEquals(Screen.Threads, v.state.value.screen)
        assertNull(threads.meta(id))
        assertTrue(v.state.value.threads.isEmpty())
    }

    @Test fun `changing the model sticks to the thread`() {
        val d = deps(); install("a.gguf"); install("b.gguf")
        val v = vm(d)
        v.newThread()
        v.chooseThreadModel("b.gguf")
        assertEquals("b.gguf", v.state.value.chat!!.model)
        assertEquals("b.gguf", threads.meta(v.state.value.chat!!.threadId)!!.model)
    }

    @Test fun `a thread left running by a killed app is shown as interrupted`() {
        val d = deps(); install()
        val t = threads.create("m.gguf", "Old")
        threads.setRun(t.id, RunState.Running)
        val v = vm(d)
        assertEquals(ThreadStatus.Interrupted, v.state.value.threadStatus[t.id])
    }

    @Test fun `settings are saved with the token kept in the secret store`() {
        val d = deps()
        val v = vm(d)
        v.openSettings()
        v.saveSettings(v.state.value.settings.copy(numCtx = 100), " hf_abc ")
        assertEquals(1_024, v.state.value.settings.numCtx) // clamped
        assertEquals("hf_abc", v.state.value.hfToken)
        assertEquals("hf_abc", d.secrets.get(HF_TOKEN_SECRET))
        assertEquals(Screen.Threads, v.state.value.screen)
    }

    @Test fun `a download shows progress then lands in the installed list`() = runTest {
        MockWebServer().use { server ->
            val data = ByteArray(200_000) { (it % 97).toByte() }
            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            val d = deps(hub = HuggingFaceClient(base = server.url("/")))
            val v = vm(d)
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            v.download("owner/repo", HfFile("sub/model-Q4_K_M.gguf", data.size.toLong(), sha))
            await { v.state.value.installed.isNotEmpty() }
            assertEquals(listOf("owner__repo__model-Q4_K_M.gguf"), v.state.value.installed.map { it.fileName })
            assertTrue(v.state.value.models.downloads.isEmpty())
        }
    }

    @Test fun `a failed download stays on screen with its reason until dismissed`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val v = vm(deps(hub = HuggingFaceClient(base = server.url("/"))))
            v.download("owner/gated", HfFile("m.gguf", 1_000, null))
            await { v.state.value.models.downloads.values.any { it.error != null } }
            val failed = v.state.value.models.downloads.values.single()
            assertNotNull(failed.error)
            assertTrue(failed.error!!.contains("gated"))
            assertTrue(v.state.value.installed.isEmpty())
            v.dismissDownloadError(failed.fileName)
            assertTrue(v.state.value.models.downloads.isEmpty())
        }
    }

    @Test fun `a failed download can be retried and then lands in the list`() = runTest {
        MockWebServer().use { server ->
            val data = ByteArray(50_000) { (it % 89).toByte() }
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            server.enqueue(MockResponse().setResponseCode(403))
            val v = vm(deps(hub = HuggingFaceClient(base = server.url("/"))))
            val file = HfFile("m-Q4_K_M.gguf", data.size.toLong(), sha)
            v.download("owner/repo", file)
            val name = "owner__repo__m-Q4_K_M.gguf"
            await { v.state.value.models.downloads[name]?.error != null }
            assertEquals(file, v.state.value.models.downloads[name]!!.file)

            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            v.retryDownload(name)
            await { v.state.value.installed.any { it.fileName == name } }
            assertTrue(v.state.value.models.downloads.isEmpty())
        }
    }

    @Test fun `a cancelled download leaves a listed partial file that can be deleted`() {
        val d = deps()
        File(store.dir, "owner__repo__big-Q4_K_M.gguf.part").writeBytes(ByteArray(2_000))
        val v = vm(d)
        assertEquals(listOf("owner__repo__big-Q4_K_M.gguf" to 2_000L), v.state.value.partials.map { it.fileName to it.sizeBytes })
        assertTrue(v.state.value.installed.isEmpty())
        v.deletePartial("owner__repo__big-Q4_K_M.gguf")
        assertTrue(v.state.value.partials.isEmpty())
        assertFalse(File(store.dir, "owner__repo__big-Q4_K_M.gguf.part").exists())
    }

    @Test fun `the GPU is used when asked, and the guard is released after the reply`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals(listOf(true), gpuRequests)
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `with the GPU switched off the model stays on the CPU`() {
        val d = deps(); install()
        d.settings.save(d.settings.load().copy(useGpu = false))
        val v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals(listOf(false), gpuRequests)
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `a GPU that cannot load falls back to the CPU and the reply still arrives`() {
        val d = deps(); install()
        gpuLoadFails = true
        val v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals(listOf(true, false), gpuRequests)
        assertEquals("ok", (v.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        assertNull(v.state.value.error)
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `if the app died while the GPU was in use the GPU is turned off on the next start`() {
        val d = deps(); install()
        guard.arm() // what is left behind by a crash or a kill during GPU use
        val v = vm(d)
        assertFalse(v.state.value.settings.useGpu)
        assertFalse(d.settings.load().useGpu)
        assertTrue(v.state.value.error!!.contains("GPU stopped the app"))
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `closing the app on purpose is not blamed on the GPU`() = runTest {
        val originalKill = KillSwitch.kill
        KillSwitch.kill = { }
        try {
            val gate = CompletableDeferred<Unit>()
            val blocking = object : ModelClient {
                override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                    gate.await(); return ModelReply(Message.assistant("never"))
                }
            }
            val d = deps(model = { blocking }); install()
            val v = vm(d)
            v.newThread()
            v.send("go")
            assertTrue("armed while the model is working on the GPU", guard.wasInterrupted())
            KillSwitch.engage("test")
            assertFalse(guard.wasInterrupted())
        } finally {
            KillSwitch.kill = originalKill
        }
    }
}
