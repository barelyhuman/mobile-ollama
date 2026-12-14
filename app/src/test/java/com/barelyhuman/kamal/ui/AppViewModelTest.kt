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
import kotlinx.coroutines.launch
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
        override var gpuLayers: Int = -1
        override var recurrent: Boolean = false
        override fun close() { closed = true }
    }

    private lateinit var store: ModelStore
    private lateinit var threads: FileThreadStore
    private val loaded = mutableListOf<Loaded>()
    private val gpuRequests = mutableListOf<Boolean>()
    private var gpuLoadFails = false
    /** What the fake engine says it put on the GPU; -1 keeps the common "it does not say" case. */
    private var gpuLayersTaken = -1
    /** What the fake engine says about the architecture: a model with Mamba/SSM layers is kept on the CPU. */
    private var recurrent = false
    private lateinit var guard: GpuGuard

    private fun deps(model: () -> ModelClient = { object : ModelClient { override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit) = ModelReply(Message.assistant("ok")) } }, hub: HuggingFaceClient? = null): AppDeps {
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
                Loaded(model()).also { it.gpuLayers = if (gpu) gpuLayersTaken else 0; it.recurrent = recurrent; loaded += it }
            },
            totalRamBytes = { 8_000_000_000 },
        )
    }

    private var now = 0L
    private fun vm(d: AppDeps) = AppViewModel(d, runDispatcher = dispatcher, ioDispatcher = dispatcher, clock = { now })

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
        assertFalse("the model stays loaded after the reply", loaded.single().closed)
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

    @Test fun `stop ends a reply that is still being written and keeps the model loaded`() = runTest {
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
        assertFalse(loaded.single().closed)
        assertFalse("an idle model is not armed", guard.wasInterrupted())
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
        // Settings must be able to say why the switch is off, so it does not look like a choice.
        assertTrue(v.state.value.settings.gpuTurnedOff)
        assertTrue(d.settings.load().gpuTurnedOff)
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `a GPU that writes slower than the CPU is turned off by itself`() {
        // What the phone's log showed: Qwen3 4B wrote 4.9 tok/s on the CPU and 3.8 on the Adreno 810.
        var tps = 4.9
        var onGpu = false
        val timed = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit) =
                ModelReply(Message.assistant("hi"), promptTokens = 400, completionTokens = 10, promptMs = 1_000, genMs = (10_000 / tps).toLong())
        }
        val d0 = deps(model = { timed }); install()
        val d = AppDeps(
            threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard,
            loadModel = d0.loadModel, log = com.barelyhuman.kamal.data.AppLog(File(tmp.root, "app.log")),
        )
        val v = vm(d)
        v.newThread()
        v.saveSettings(v.state.value.settings.copy(useGpu = false), "")
        v.send("one") // the CPU baseline

        // Now the same file on the GPU, slower: the app must notice and switch it off.
        gpuLayersTaken = -1
        tps = 3.8
        v.saveSettings(v.state.value.settings.copy(useGpu = true), "")
        v.send("two")

        assertTrue("log: " + v.logText("h"), v.logText("h").contains("The GPU wrote at"))
        assertFalse("the GPU is off now", v.state.value.settings.useGpu)
        assertFalse(d.settings.load().useGpu)
        assertTrue(v.state.value.settings.gpuTurnedOff)
        val note = v.state.value.settings.gpuTurnedOffNote
        assertTrue(note, note.contains("3.8 tok/s") && note.contains("4.9"))
        val log = v.logText("h")
        assertTrue(log, log.contains("The GPU wrote at 3.8 tok/s on this model; the CPU managed 4.9"))
        v.send("three")
        assertEquals("the next reply runs on the CPU", false, gpuRequests.last())
    }

    @Test fun `a GPU that writes faster than the CPU is kept`() {
        var tps = 4.9
        val timed = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit) =
                ModelReply(Message.assistant("hi"), promptTokens = 400, completionTokens = 10, promptMs = 1_000, genMs = (10_000 / tps).toLong())
        }
        val d = deps(model = { timed }); install()
        val v = vm(d)
        v.newThread()
        v.saveSettings(v.state.value.settings.copy(useGpu = false), "")
        v.send("one")
        tps = 9.0 // a GPU that does help, as on a smaller model
        v.saveSettings(v.state.value.settings.copy(useGpu = true), "")
        v.send("two")
        assertTrue(v.state.value.settings.useGpu)
        assertFalse(v.state.value.settings.gpuTurnedOff)
    }

    @Test fun `turning the GPU back on and saving clears the note about it`() {
        val d = deps(); install()
        guard.arm()
        val v = vm(d)
        v.saveSettings(v.state.value.settings.copy(useGpu = true), "")
        assertTrue(v.state.value.settings.useGpu)
        assertFalse(v.state.value.settings.gpuTurnedOff)
        assertFalse(d.settings.load().gpuTurnedOff)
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

    @Test fun `a GPU load that took no layers is not treated as one`() = runTest {
        gpuLayersTaken = 0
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
        // Nothing runs on the GPU, so a kill now must not be blamed on it.
        assertFalse("not armed when the GPU took no layers", guard.wasInterrupted())
        assertEquals(listOf(true), gpuRequests)
    }

    // --- model kept loaded ---

    @Test fun `a model with Mamba layers stays on the CPU even with the GPU on`() {
        val d0 = deps(); install()
        recurrent = true
        val log = com.barelyhuman.kamal.data.AppLog(File(tmp.root, "app.log"))
        val d = AppDeps(threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard, loadModel = d0.loadModel, log = log)
        val v = vm(d)
        v.newThread()
        v.send("one")
        val text = v.logText("h")
        assertTrue(text, text.contains("Mamba layers, which are slower on the GPU"))
        assertTrue(text, text.contains("CPU, Mamba model (the GPU is slower for it)"))
        assertFalse("nothing runs on the GPU, so a kill must not be blamed on it", guard.wasInterrupted())
    }

    @Test fun `two replies load the model once`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("one"); v.send("two")
        assertEquals(1, loaded.size)
        assertFalse(loaded.single().closed)
        assertEquals(2, v.state.value.chat!!.items.count { it is ChatItem.Assistant })
    }

    @Test fun `changing the context size closes the model and loads again`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("one")
        v.saveSettings(v.state.value.settings.copy(numCtx = 8_192), "")
        assertTrue("closed as soon as the settings are saved", loaded[0].closed)
        v.send("two")
        assertEquals(2, loaded.size)
        assertFalse(loaded[1].closed)
    }

    @Test fun `changing the temperature does not reload`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("one")
        v.saveSettings(v.state.value.settings.copy(temperature = 1.3), "")
        v.send("two")
        assertEquals(1, loaded.size)
        assertFalse(loaded[0].closed)
    }

    @Test fun `the temperature of each reply reaches the model`() {
        val temps = mutableListOf<Float>()
        val d0 = deps(); install()
        val d = AppDeps(
            threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard,
            loadModel = { _, _, _ ->
                object : LoadedModel, ModelClient by ScriptedModel(listOf(Message.assistant("a"), Message.assistant("b"))) {
                    override fun client(temperature: Float): ModelClient { temps += temperature; return this }
                    override fun close() {}
                }
            },
        )
        val v = vm(d)
        v.newThread()
        v.send("one")
        v.saveSettings(v.state.value.settings.copy(temperature = 1.5), "")
        v.send("two")
        assertEquals(listOf(0.7f, 1.5f), temps)
    }

    @Test fun `replies in two threads run one after the other with one model`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var running = 0; var maxRunning = 0
        val slow = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                running++; maxRunning = maxOf(maxRunning, running)
                try { gate.await() } finally { running-- }
                return ModelReply(Message.assistant("done"))
            }
        }
        val d = deps(model = { slow }); install()
        val v = vm(d)
        v.newThread(); val first = v.state.value.chat!!.threadId
        v.send("a")
        v.closeChat()
        v.newThread(); val second = v.state.value.chat!!.threadId
        v.send("b")
        assertEquals(ThreadStatus.Running, v.state.value.threadStatus[first])
        assertEquals(1, running)
        gate.complete(Unit)
        assertEquals(1, maxRunning)
        assertEquals(1, loaded.size)
        assertEquals(RunState.Idle, threads.meta(first)!!.runState)
        assertEquals(RunState.Idle, threads.meta(second)!!.runState)
    }

    @Test fun `a reply waiting for the model can be stopped`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val blocking = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                gate.await(); return ModelReply(Message.assistant("x"))
            }
        }
        val d = deps(model = { blocking }); install()
        val v = vm(d)
        v.newThread(); v.send("a"); v.closeChat()
        v.newThread(); val second = v.state.value.chat!!.threadId
        v.send("b")
        v.stop()
        assertEquals(RunState.Stopped, threads.meta(second)!!.runState)
        assertFalse(v.state.value.running)
        gate.complete(Unit)
        assertEquals(1, loaded.size)
    }

    @Test fun `an idle model is unloaded after five minutes`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("hi")
        dispatcher.scheduler.advanceTimeBy(299_000)
        assertFalse(loaded.single().closed)
        dispatcher.scheduler.advanceTimeBy(2_000)
        assertTrue(loaded.single().closed)
        v.send("again")
        assertEquals(2, loaded.size)
    }

    @Test fun `using the model again restarts the idle timer`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("hi")
        dispatcher.scheduler.advanceTimeBy(200_000)
        v.send("again")
        dispatcher.scheduler.advanceTimeBy(200_000)
        assertFalse(loaded.single().closed)
        dispatcher.scheduler.advanceTimeBy(101_000)
        assertTrue(loaded.single().closed)
    }

    @Test fun `deleting the loaded model closes it`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("hi")
        v.deleteModel("m.gguf")
        assertTrue(loaded.single().closed)
    }

    @Test fun `deleting another model leaves the loaded one`() {
        val d = deps(); install(); install("other.gguf")
        val v = vm(d)
        v.newThread()
        v.send("hi")
        v.deleteModel("other.gguf")
        assertFalse(loaded.single().closed)
    }

    @Test fun `the GPU guard is not armed while a loaded model sits idle`() {
        val d = deps(); install()
        val v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals(listOf(true), gpuRequests)
        assertFalse(guard.wasInterrupted())
        v.send("again")
        assertFalse(guard.wasInterrupted())
    }

    @Test fun `memory pressure closes an idle model, but being put in the background does not`() {
        val trim = mutableListOf<(Int) -> Unit>()
        val d0 = deps(); install()
        val d = AppDeps(
            threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard,
            loadModel = d0.loadModel, onTrimMemory = { trim += it; { } },
        )
        val v = vm(d)
        v.newThread()
        v.send("hi")
        trim.single()(20) // TRIM_MEMORY_UI_HIDDEN: not yet
        assertFalse(loaded.single().closed)
        trim.single()(40) // TRIM_MEMORY_BACKGROUND: still only backgrounded, the model is kept
        assertFalse(loaded.single().closed)
        trim.single()(60) // TRIM_MEMORY_MODERATE: the system is really short of memory
        assertTrue(loaded.single().closed)
    }

    @Test fun `memory pressure during a reply closes the model right after it`() = runTest {
        val trim = mutableListOf<(Int) -> Unit>()
        val gate = CompletableDeferred<Unit>()
        val blocking = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                gate.await(); return ModelReply(Message.assistant("x"))
            }
        }
        val d0 = deps(model = { blocking }); install()
        val d = AppDeps(
            threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard,
            loadModel = d0.loadModel, onTrimMemory = { trim += it; { } },
        )
        val v = vm(d)
        v.newThread()
        v.send("hi")
        trim.single()(80)
        assertFalse("still in use", loaded.single().closed)
        gate.complete(Unit)
        assertTrue(loaded.single().closed)
    }

    @Test fun `a second reply says it reused the model`() {
        val d0 = deps(); install()
        val log = com.barelyhuman.kamal.data.AppLog(File(tmp.root, "app.log"))
        val d = AppDeps(threads = d0.threads, settings = d0.settings, secrets = d0.secrets, store = d0.store, gpuGuard = d0.gpuGuard, loadModel = d0.loadModel, log = log)
        val v = vm(d)
        v.newThread()
        v.send("one"); v.send("two")
        val text = v.logText("h")
        assertTrue(text, text.contains("kept loaded"))
        assertTrue(text, text.contains("reused loaded model"))
    }

    // --- phase and streaming ---

    private fun phaseOf(v: AppViewModel) = v.state.value.chat?.phase

    @Test fun `a reply goes through loading and reading, a later one only reading`() {
        val seen = mutableListOf<RunPhase?>()
        lateinit var v: AppViewModel
        val base = deps(model = {
            object : ModelClient {
                override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                    seen += phaseOf(v); return ModelReply(Message.assistant("ok"))
                }
            }
        }); install()
        val d = AppDeps(
            threads = base.threads, settings = base.settings, secrets = base.secrets, store = base.store, gpuGuard = base.gpuGuard,
            loadModel = { f, st, g -> seen += phaseOf(v); base.loadModel(f, st, g) },
        )
        v = vm(d)
        v.newThread()
        v.send("one")
        assertEquals(listOf(RunPhase.Loading, RunPhase.Reading), seen)
        assertNull(phaseOf(v))
        seen.clear()
        v.send("two")
        assertEquals(listOf<RunPhase?>(RunPhase.Reading), seen)
    }

    @Test fun `writing shows a live speed, a tool shows its word, and the phase clears at the end`() {
        val seen = mutableListOf<Pair<String, RunPhase?>>()
        lateinit var v: AppViewModel
        val model = object : ModelClient {
            var calls = 0
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                seen += "chat" to phaseOf(v)
                if (calls++ == 0) return ModelReply(callMessage(toolCall("web_search", "query" to "x")))
                for (i in 1..6) { now += 250; onText("w$i ") }
                seen += "written" to phaseOf(v)
                return ModelReply(Message.assistant("w1 w2 w3 w4 w5 w6 "))
            }
        }
        val search = object : com.barelyhuman.kamal.assistant.Tool {
            override val name = "web_search"
            override val description = "d"
            override val params = emptyList<com.barelyhuman.kamal.assistant.Param>()
            override val readOnly = true
            override suspend fun execute(args: com.barelyhuman.kamal.assistant.Args): com.barelyhuman.kamal.assistant.ToolResult {
                seen += "tool" to phaseOf(v); return com.barelyhuman.kamal.assistant.ToolResult("results")
            }
        }
        val base = deps(model = { model }); install()
        val d = AppDeps(
            threads = base.threads, settings = base.settings, secrets = base.secrets, store = base.store, gpuGuard = base.gpuGuard,
            loadModel = base.loadModel, tools = { listOf(search) },
        )
        v = vm(d)
        v.newThread()
        v.send("hi")
        assertEquals(RunPhase.Reading, seen[0].second)
        assertEquals(RunPhase.Tool("web_search"), seen.first { it.first == "tool" }.second)
        assertEquals("Reading again after the tool", RunPhase.Reading, seen.filter { it.first == "chat" }[1].second)
        val writing = seen.first { it.first == "written" }.second as RunPhase.Writing
        assertEquals(4.0, writing.tokPerSec!!, 0.2) // one piece per 250 ms
        assertNull(phaseOf(v))
    }

    @Test fun `reopening a thread whose reply is running shows its phase`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val blocking = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                onText("a"); gate.await(); return ModelReply(Message.assistant("a"))
            }
        }
        val d = deps(model = { blocking }); install()
        val v = vm(d)
        v.newThread()
        val id = v.state.value.chat!!.threadId
        v.send("go")
        v.closeChat()
        assertNull(v.state.value.chat)
        v.openThread(id)
        assertTrue(v.state.value.chat!!.phase is RunPhase.Writing)
        gate.complete(Unit)
        assertNull(v.state.value.chat!!.phase)
    }

    @Test fun `phase words`() {
        assertEquals("Searching", RunPhase.Tool("web_search").label())
        assertEquals("Reading a page", RunPhase.Tool("web_fetch").label())
        assertEquals("Saving note", RunPhase.Tool("remember").label())
        assertEquals("Saving note", RunPhase.Tool("forget").label())
        assertEquals("Writing 6.1 tok/s", RunPhase.Writing(6.1).label())
        assertEquals("Writing", RunPhase.Writing(null).label())
        assertEquals("Writing", RunPhase.Writing(6.1).spoken())
    }

    @Test fun `a burst of streamed pieces is published rarely and ends exact`() = runTest {
        var emissions = 0
        val model = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                for (i in 1..100) { now += 1; onText("p$i ") }
                return ModelReply(Message.assistant((1..100).joinToString("") { "p$it " }))
            }
        }
        val d = deps(model = { model }); install()
        val v = vm(d)
        v.newThread()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { v.state.collect { emissions++ } }
        val before = emissions
        v.send("go")
        val during = emissions - before
        assertTrue("$during emissions for 100 pieces", during < 25)
        assertEquals((1..100).joinToString("") { "p$it " }, (v.state.value.chat!!.items.last() as ChatItem.Assistant).text)
    }

    @Test fun `the last piece of a burst still shows up on its own`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val model = object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
                now += 1; onText("a"); now += 1; onText("b"); gate.await(); return ModelReply(Message.assistant("ab"))
            }
        }
        val d = deps(model = { model }); install()
        val v = vm(d)
        v.newThread()
        v.send("go")
        dispatcher.scheduler.advanceTimeBy(60)
        assertEquals("ab", (v.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        gate.complete(Unit)
    }
}
