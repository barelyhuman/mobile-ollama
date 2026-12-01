package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.agent.AppSettings
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.Message
import com.barelyhuman.kamal.agent.ModelClient
import com.barelyhuman.kamal.agent.ModelInfo
import com.barelyhuman.kamal.agent.RemoteToolbox
import com.barelyhuman.kamal.agent.ToolStatus
import com.barelyhuman.kamal.agent.eval.ScriptedModel
import com.barelyhuman.kamal.agent.eval.callMessage
import com.barelyhuman.kamal.agent.eval.toolCall
import com.barelyhuman.kamal.agent.thread.FileThreadStore
import com.barelyhuman.kamal.bootstrap.ExecResult
import com.barelyhuman.kamal.bootstrap.HostKeyCheck
import com.barelyhuman.kamal.bootstrap.HostKey
import com.barelyhuman.kamal.bootstrap.RemoteShell
import com.barelyhuman.kamal.bootstrap.SshAuth
import com.barelyhuman.kamal.bootstrap.SshException
import com.barelyhuman.kamal.bootstrap.SshTarget
import com.barelyhuman.kamal.bootstrap.SshKeyMaterial
import com.barelyhuman.kamal.bootstrap.digitalocean.DigitalOceanApi
import com.barelyhuman.kamal.bootstrap.digitalocean.DigitalOceanException
import com.barelyhuman.kamal.bootstrap.digitalocean.DoDroplet
import com.barelyhuman.kamal.bootstrap.digitalocean.DoRegion
import com.barelyhuman.kamal.bootstrap.digitalocean.DoSize
import com.barelyhuman.kamal.bootstrap.digitalocean.DropletSetup
import kotlinx.coroutines.yield
import com.barelyhuman.kamal.data.AppLog
import com.barelyhuman.kamal.data.Backend
import com.barelyhuman.kamal.data.InMemoryRemoteEnvironmentStore
import com.barelyhuman.kamal.data.RemoteEnvironment
import com.barelyhuman.kamal.runner.ModelFactory
import com.barelyhuman.kamal.runner.RunnerServer
import com.barelyhuman.kamal.data.InMemorySecretStore
import com.barelyhuman.kamal.data.InMemorySettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import com.barelyhuman.kamal.agent.RemoteRuns
import com.barelyhuman.kamal.agent.RunStatus
import com.barelyhuman.kamal.agent.thread.RunState
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val cloud = Backend("https://ollama.com")
    private val scripts = ArrayDeque<List<Message>>()
    private var models: List<ModelInfo> = listOf(ModelInfo("zeta"), ModelInfo("alpha"))
    private lateinit var threads: FileThreadStore
    private lateinit var settings: InMemorySettingsStore
    private lateinit var secrets: InMemorySecretStore
    private lateinit var appLog: AppLog

    @Before fun stores() {
        var tick = 1_000L // distinct, increasing times: two threads made in the same millisecond have no defined order
        threads = FileThreadStore(File(tmp.root, "threads"), clock = { tick++ })
        settings = InMemorySettingsStore(AppSettings(defaultModel = "test-model"))
        secrets = InMemorySecretStore().also { it.put(cloud.secretName, "k") }
        appLog = AppLog(File(tmp.root, "logs/app.log"), knownSecrets = { listOfNotNull(secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET)) })
    }
    private val environments = InMemoryRemoteEnvironmentStore()
    private val orphans = com.barelyhuman.kamal.data.InMemoryOrphanDropletStore()
    private var connectHook: (SshTarget, SshAuth, HostKeyCheck) -> RemoteShell = { _, _, _ -> throw SshException("no machine") }
    private var toolboxHook: (RemoteEnvironment, String, String) -> RemoteToolbox = { env, token, ws -> RemoteToolbox(env.url, token, ws, env.certSha256.ifBlank { null }) }
    private var runsHook: (RemoteEnvironment, String) -> RemoteRuns = { env, token -> RemoteRuns(env.url, token, env.certSha256.ifBlank { null }) }
    private var runner: RunnerServer? = null
    private var lastModel: ScriptedModel? = null
    /** The model name each run's client was made for, in order. */
    private val factoryModels = mutableListOf<String>()
    /** When set, listing models fails with this message. */
    private var modelsError: String? = null
    private val digitalOcean = FakeDigitalOcean()
    private val doLogin = SshKeyMaterial.generate(2048)
    private val doHost = SshKeyMaterial.generate(2048)
    private var doMachine: RemoteShell? = null
    private var virtualClock = 0L
    private var crashText: String? = null
    private var slowSleep = false // a real, cancellable wait, for tests that must catch setup in the middle

    @After fun tearDown() { Dispatchers.resetMain(); runner?.stop() }

    /**
     * Builds a ViewModel on the shared stores, so calling it again is a "restart". Pass [withKey] or [initial]
     * only to change the starting state; leaving them out keeps whatever the test saved.
     */
    private fun TestScope.newVm(withKey: Boolean? = null, initial: AppSettings? = null): AppViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        if (withKey == false) secrets.put(cloud.secretName, null)
        if (initial != null) settings.save(initial)
        val deps = AppDeps(
            threads = threads, settings = settings, secrets = secrets,
            modelFactory = { _, m, _ -> factoryModels += m; ScriptedModel(scripts.removeFirst()).also { lastModel = it } as ModelClient },
            listModels = { _, _ -> modelsError?.let { throw java.io.IOException(it) } ?: models },
            environments = environments,
            runnerDist = { "dist".toByteArray() },
            sshConnect = { t, a, c -> connectHook(t, a, c) },
            remoteToolbox = { env, token, ws -> toolboxHook(env, token, ws) },
            remoteRuns = { env, token -> runsHook(env, token) },
            log = appLog,
            orphans = orphans,
            crashReport = { crashText },
            clearCrashReport = { crashText = null },
            digitalOcean = { token -> digitalOcean.also { it.tokens += token } },
            dropletSetup = { api, dist, onUndeleted ->
                val keys = ArrayDeque(listOf(doLogin, doHost))
                DropletSetup(
                    api, dist,
                    connect = { _, _, check ->
                        if (!check.trust("203.0.113.77", HostKey("rsa-sha2-512", doHost.fingerprint))) throw SshException("Setup stopped: the server's host key was not trusted.")
                        doMachine ?: throw SshException("no machine")
                    },
                    newKey = { keys.removeFirst() },
                    sleep = { virtualClock += it; if (slowSleep) kotlinx.coroutines.delay(30_000) else yield() },
                    now = { virtualClock },
                    onUndeleted = onUndeleted, deleteBackoffMs = 0,
                )
            },
        )
        return AppViewModel(deps, dispatcher, ioDispatcher = Dispatchers.IO)
    }

    private fun write(path: String, content: String) = callMessage(toolCall("write_file", "path" to path, "content" to content))

    @Test fun `without a key a new thread sends you to settings`() = runTest {
        val vm = newVm(withKey = false)
        assertTrue(vm.state.value.needsKey)
        vm.newThread()
        assertEquals(Screen.Settings, vm.state.value.screen)
        assertTrue(vm.state.value.settingsMessage!!.contains("API key"))
        assertTrue(threads.list().isEmpty())
    }

    @Test fun `saved settings and key survive a restart and are checked first`() = runTest {
        val vm = newVm(withKey = false)
        vm.openSettings()
        vm.saveSettings(AppSettings(baseUrl = "ollama.com"), "k")
        assertEquals(Screen.Settings, vm.state.value.screen)
        assertTrue(vm.state.value.settingsMessage!!.contains("http"))
        vm.saveSettings(AppSettings(baseUrl = "https://ollama.com", defaultModel = "glm", numCtx = 8192), " secret ")
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertFalse(vm.state.value.needsKey)

        val restarted = newVm()
        assertEquals("glm", restarted.state.value.settings.defaultModel)
        assertEquals(8192, restarted.state.value.settings.numCtx)
        assertEquals("secret", restarted.state.value.apiKey)
    }

    @Test fun `keys are only accepted over https and never saved otherwise`() = runTest {
        val vm = newVm(withKey = false)
        vm.saveSettings(AppSettings(baseUrl = "http://192.168.1.5:11434"), "k")
        assertEquals("API keys are only sent over https://", vm.state.value.settingsMessage)
        assertNull(secrets.get(Backend("http://192.168.1.5:11434").secretName))
        vm.saveSettings(AppSettings(baseUrl = "http://192.168.1.5:11434"), "")
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertFalse(vm.state.value.needsKey)
    }

    @Test fun `test connection lists models`() = runTest {
        val vm = newVm()
        vm.openSettings()
        vm.testConnection(AppSettings(), "k")
        advanceUntilIdle()
        assertEquals(listOf("alpha", "zeta"), vm.state.value.models.map { it.name })
        assertEquals("Connected: 2 models available", vm.state.value.settingsMessage)
    }

    @Test fun `with no default model a picker offers the models`() = runTest {
        val vm = newVm(initial = AppSettings())
        vm.newThread()
        advanceUntilIdle()
        assertTrue(vm.state.value.modelPickerOpen)
        assertEquals(2, vm.state.value.models.size)
        vm.createThread("alpha")
        assertFalse(vm.state.value.modelPickerOpen)
        assertEquals("alpha", vm.state.value.chat!!.model)
        assertEquals(Screen.Chat, vm.state.value.screen)
    }

    @Test fun `a write waits for approval, then lands in this thread's workspace`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("hello.txt", "hi"), Message.assistant("Created hello.txt."))

        vm.send("make hello.txt")
        advanceUntilIdle()
        assertEquals("write_file", vm.state.value.pendingApproval?.toolName)
        assertTrue(vm.state.value.running)
        assertFalse(File(threads.workspace(id), "hello.txt").exists())

        vm.respond(true)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.running)
        assertNull(s.pendingApproval)
        assertEquals("hi", File(threads.workspace(id), "hello.txt").readText())
        val tool = s.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single()
        assertEquals(ToolStatus.Done, tool.status)
        assertEquals("Created hello.txt.", (s.chat!!.items.last() as ChatItem.Assistant).text)
        assertEquals(listOf("user", "assistant", "tool", "assistant"), threads.messages(id).map { it.role })
        assertEquals("make hello.txt", s.chat!!.title)
        assertEquals("make hello.txt", threads.meta(id)!!.title)
    }

    @Test fun `denying a write leaves no file and the agent is told`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("no.txt", "x"), Message.assistant("Understood."))
        vm.send("write it")
        advanceUntilIdle()
        vm.respond(false)
        advanceUntilIdle()
        assertFalse(File(threads.workspace(id), "no.txt").exists())
        assertTrue(threads.messages(id).any { it.role == "tool" && it.content.contains("declined") })
        assertEquals(ToolStatus.Error, vm.state.value.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single().status)
    }

    @Test fun `threads keep separate transcripts, notes and files`() = runTest {
        val vm = newVm()
        vm.newThread()
        val a = vm.state.value.chat!!.threadId
        scripts += listOf(callMessage(toolCall("remember", "note" to "Name is Priya")), Message.assistant("Noted."))
        vm.send("remember my name is Priya")
        advanceUntilIdle()
        assertTrue(vm.state.value.chat!!.notes.contains("Priya"))
        vm.closeChat()

        vm.newThread()
        val b = vm.state.value.chat!!.threadId
        assertTrue(a != b)
        assertEquals("", vm.state.value.chat!!.notes)
        assertTrue(vm.state.value.chat!!.items.isEmpty())
        assertTrue(threads.messages(b).isEmpty())
        vm.closeChat()
        assertEquals(2, vm.state.value.threads.size)

        vm.openThread(a)
        assertTrue(vm.state.value.chat!!.notes.contains("Priya"))
        assertEquals(3, vm.state.value.chat!!.items.size) // user, remember call, reply
        assertEquals(ToolStatus.Done, vm.state.value.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single().status)
    }

    @Test fun `always allow runs a write without asking`() = runTest {
        val vm = newVm(initial = AppSettings(defaultModel = "test-model", alwaysAllow = true))
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("hello.txt", "hi"), Message.assistant("Created hello.txt."))

        vm.send("make hello.txt")
        advanceUntilIdle()
        assertNull(vm.state.value.pendingApproval)
        assertFalse(vm.state.value.running)
        assertEquals("hi", File(threads.workspace(id), "hello.txt").readText())
    }

    @Test fun `leaving a chat does not stop the run, the list flags the waiting approval, and reopening shows it`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("late.txt", "x"), Message.assistant("All done."))
        vm.send("write")
        advanceUntilIdle()
        assertNotNull(vm.state.value.pendingApproval)

        vm.closeChat()
        advanceUntilIdle()
        assertNull("the open chat is gone, so no sheet", vm.state.value.pendingApproval)
        assertEquals(ThreadStatus.NeedsApproval, vm.state.value.threadStatus[id])
        assertFalse(File(threads.workspace(id), "late.txt").exists())

        vm.openThread(id)
        assertTrue(vm.state.value.running)
        assertEquals("write_file", vm.state.value.pendingApproval?.toolName)
        vm.respond(true)
        advanceUntilIdle()
        assertEquals("x", File(threads.workspace(id), "late.txt").readText())
        assertFalse(vm.state.value.running)
        assertNull(vm.state.value.threadStatus[id])
        val saved = threads.messages(id)
        assertEquals(saved.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }, saved.count { it.role == "tool" })
    }

    @Test fun `a run that finishes while you are away is flagged as a new reply until you open it`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(Message.assistant("Here is your answer."))
        vm.send("question")
        vm.closeChat() // gone before the model has even answered
        advanceUntilIdle()
        assertEquals(ThreadStatus.NewReply, vm.state.value.threadStatus[id])
        assertTrue(threads.meta(id)!!.unread)

        vm.openThread(id)
        assertNull(vm.state.value.threadStatus[id])
        assertFalse(threads.meta(id)!!.unread)
        assertEquals("Here is your answer.", (vm.state.value.chat!!.items.last() as ChatItem.Assistant).text)
    }

    @Test fun `a run you watched finish is not flagged`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(Message.assistant("Done."))
        vm.send("go")
        advanceUntilIdle()
        vm.closeChat()
        assertNull(vm.state.value.threadStatus[id])
    }

    @Test fun `two threads run at once and nothing from one shows up in the other`() = runTest {
        val vm = newVm()
        vm.newThread()
        val a = vm.state.value.chat!!.threadId
        scripts += listOf(write("a.txt", "from A"), Message.assistant("A finished."))
        vm.send("task A")
        advanceUntilIdle()
        assertNotNull(vm.state.value.pendingApproval)

        vm.closeChat()
        vm.newThread()
        val b = vm.state.value.chat!!.threadId
        assertTrue(a != b)
        assertFalse("B has no run of its own", vm.state.value.running)
        assertNull(vm.state.value.pendingApproval)
        vm.respond(true) // answers only the open thread; A must stay waiting
        advanceUntilIdle()
        assertEquals(ThreadStatus.NeedsApproval, vm.state.value.threadStatus[a])

        scripts += listOf(Message.assistant("B says hi."))
        vm.send("task B")
        advanceUntilIdle()
        val bItems = vm.state.value.chat!!.items
        assertEquals(listOf("task B", "B says hi."), bItems.map { (it as? ChatItem.User)?.text ?: (it as ChatItem.Assistant).text })
        assertEquals(listOf("user", "assistant"), threads.messages(b).map { it.role })
        assertEquals(listOf("user", "assistant"), vm.state.value.chat!!.let { threads.messages(it.threadId) }.map { it.role })

        vm.closeChat()
        vm.openThread(a)
        vm.respond(true)
        advanceUntilIdle()
        assertEquals("from A", File(threads.workspace(a), "a.txt").readText())
        assertTrue(File(threads.workspace(a), "a.txt").exists() && !File(threads.workspace(b), "a.txt").exists())
        assertEquals("A finished.", (vm.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        assertEquals(listOf("user", "assistant", "tool", "assistant"), threads.messages(a).map { it.role })
    }

    @Test fun `always allow releases waiting approvals in every thread`() = runTest {
        val vm = newVm()
        vm.newThread()
        val a = vm.state.value.chat!!.threadId
        scripts += listOf(write("a.txt", "1"), Message.assistant("A ok."))
        vm.send("A")
        advanceUntilIdle()
        vm.closeChat()
        assertEquals(ThreadStatus.NeedsApproval, vm.state.value.threadStatus[a])

        vm.setAlwaysAllow(true)
        advanceUntilIdle()
        assertEquals("1", File(threads.workspace(a), "a.txt").readText())
        assertEquals(ThreadStatus.NewReply, vm.state.value.threadStatus[a])
    }

    @Test fun `stopping a run is remembered and shown when you come back`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("x.txt", "x"), Message.assistant("never"))
        vm.send("write")
        advanceUntilIdle()
        vm.stop()
        advanceUntilIdle()
        assertFalse(vm.state.value.running)
        vm.closeChat()
        assertEquals(ThreadStatus.Stopped, vm.state.value.threadStatus[id])
        vm.openThread(id)
        assertEquals("You stopped the last run.", vm.state.value.error)
        assertNull(vm.state.value.threadStatus[id])
    }

    @Test fun `a failed run is flagged on the list and explained when opened`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += List(3) { Message.assistant("") } // nothing, after two nudges: the loop gives up
        vm.send("go")
        advanceUntilIdle()
        assertEquals("The model returned an empty reply.", vm.state.value.error)
        vm.closeChat()
        assertEquals(ThreadStatus.Failed, vm.state.value.threadStatus[id])

        val restarted = newVm() // and it is remembered across a restart
        assertEquals(ThreadStatus.Failed, restarted.state.value.threadStatus[id])
        restarted.openThread(id)
        assertEquals("The model returned an empty reply.", restarted.state.value.error)
        assertNull(restarted.state.value.threadStatus[id])
    }

    @Test fun `a run that was going when the app died shows as interrupted after a restart`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("x.txt", "x"), Message.assistant("never"))
        vm.send("write")
        advanceUntilIdle()
        assertEquals("running is saved", com.barelyhuman.kamal.agent.thread.RunState.Running, threads.meta(id)!!.runState)

        val restarted = newVm() // the process "died": same stores, new ViewModel
        assertEquals(ThreadStatus.Interrupted, restarted.state.value.threadStatus[id])
        restarted.openThread(id)
        assertTrue(restarted.state.value.error!!.contains("interrupted"))
        assertFalse(restarted.state.value.running)
    }

    @Test fun `deleting a thread that is running cancels its run`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("x.txt", "x"), Message.assistant("never"))
        vm.send("write")
        advanceUntilIdle()
        vm.closeChat()
        vm.deleteThread(id)
        advanceUntilIdle()
        assertNull(threads.meta(id))
        assertTrue(vm.state.value.threadStatus.isEmpty())
        assertNull(vm.state.value.pendingApproval)
    }

    @Test fun `clearing notes and deleting a thread`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        threads.memory(id).write("- a fact\n")
        vm.openThread(id)
        assertEquals("- a fact\n", vm.state.value.chat!!.notes)
        vm.clearNotes()
        assertEquals("", vm.state.value.chat!!.notes)
        assertEquals("", threads.memory(id).read())
        vm.deleteThread(id)
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertTrue(vm.state.value.threads.isEmpty())
        assertNull(threads.meta(id))
    }

    // ---------- the open thread's model, the model sheet, deleting from the chat ----------

    @Test fun `choosing a model for the open thread is saved and used from the next message`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(Message.assistant("one"))
        vm.send("first")
        advanceUntilIdle()
        assertEquals(listOf("test-model"), factoryModels)

        vm.chooseThreadModel("alpha")
        assertEquals("alpha", vm.state.value.chat!!.model)
        assertEquals("alpha", threads.meta(id)!!.model)
        assertEquals("alpha", vm.state.value.threads.single { it.id == id }.model)
        assertEquals(2, threads.messages(id).size) // the transcript is untouched

        scripts += listOf(Message.assistant("two"))
        vm.send("second")
        advanceUntilIdle()
        assertEquals(listOf("test-model", "alpha"), factoryModels)

        vm.closeChat()
        vm.openThread(id)
        assertEquals("alpha", vm.state.value.chat!!.model) // and it survives reopening
        assertEquals("alpha", newVm().state.value.threads.single { it.id == id }.model) // and a restart
    }

    @Test fun `a blank model or no open thread changes nothing`() = runTest {
        val vm = newVm()
        vm.chooseThreadModel("alpha") // nothing open
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        vm.chooseThreadModel("  ")
        assertEquals("test-model", vm.state.value.chat!!.model)
        assertEquals("test-model", threads.meta(id)!!.model)
    }

    @Test fun `loading models for the sheet does not open the new-thread picker`() = runTest {
        val vm = newVm()
        vm.newThread()
        vm.loadModels()
        assertTrue(vm.state.value.loadingModels)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.loadingModels)
        assertFalse(s.modelPickerOpen)
        assertEquals(Screen.Chat, s.screen)
        assertEquals(listOf("alpha", "zeta"), s.models.map { it.name })
        assertNull(s.modelsError)
        assertNull(s.error)
    }

    @Test fun `a model list that fails to load says why in the sheet, not the chat, and a retry clears it`() = runTest {
        val vm = newVm()
        vm.newThread()
        modelsError = "Could not reach ollama.com"
        vm.loadModels()
        advanceUntilIdle()
        assertEquals("Could not reach ollama.com", vm.state.value.modelsError)
        assertFalse(vm.state.value.loadingModels)
        assertNull(vm.state.value.error)

        modelsError = null
        vm.loadModels()
        assertNull(vm.state.value.modelsError)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.models.size)
    }

    @Test fun `deleting the open thread stops its run, removes it and closes the chat`() = runTest {
        val vm = newVm()
        vm.newThread()
        val keep = vm.state.value.chat!!.threadId
        vm.closeChat()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("x.txt", "x"), Message.assistant("never"))
        vm.send("write")
        advanceUntilIdle()
        assertEquals("write_file", vm.state.value.pendingApproval?.toolName)

        vm.deleteOpenThread()
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(Screen.Threads, s.screen)
        assertNull(s.chat)
        assertNull(s.pendingApproval)
        assertFalse(s.running)
        assertNull(threads.meta(id))
        assertEquals(listOf(keep), s.threads.map { it.id })
        assertTrue(s.threadStatus.isEmpty())

        vm.deleteOpenThread() // nothing open: nothing happens
        assertNotNull(threads.meta(keep))
    }

    // ---------- renaming threads ----------

    private fun TestScope.threadWithMessage(vm: AppViewModel, text: String): String {
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(Message.assistant("ok"))
        vm.send(text)
        return id
    }

    @Test fun `a thread can be renamed from the list and the name is saved`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        vm.closeChat()
        vm.renameThread(id, "  My   project \n")
        assertEquals("My project", threads.meta(id)!!.title)
        assertEquals("My project", vm.state.value.threads.single().title)
        assertEquals("My project", newVm().state.value.threads.single().title) // survives a restart
    }

    @Test fun `renaming the open chat updates its header at once`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        vm.renameThread(id, "Release plan")
        assertEquals("Release plan", vm.state.value.chat!!.title)
        assertEquals("Release plan", threads.meta(id)!!.title)
    }

    @Test fun `a blank name, an unknown thread and renaming another thread change nothing`() = runTest {
        val vm = newVm()
        vm.newThread()
        val a = vm.state.value.chat!!.threadId
        vm.renameThread(a, "Keep me")
        vm.renameThread(a, "   \n ")
        vm.renameThread("no-such-thread", "x")
        assertEquals("Keep me", threads.meta(a)!!.title)
        vm.closeChat(); vm.newThread()
        val b = vm.state.value.chat!!.threadId
        vm.renameThread(a, "Only A changes")
        assertEquals("the open chat is B, so its title is untouched", "New thread", vm.state.value.chat!!.title)
        assertEquals("Only A changes", threads.meta(a)!!.title)
        assertEquals("New thread", threads.meta(b)!!.title)
    }

    @Test fun `names are one line and at most 80 characters`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        vm.renameThread(id, "x".repeat(200))
        assertEquals(80, threads.meta(id)!!.title.length)
    }

    @Test fun `a name you chose is never replaced by the first message`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        vm.renameThread(id, "Release plan")
        scripts += listOf(Message.assistant("ok"))
        vm.send("fix the typo in notes.txt")
        advanceUntilIdle()
        assertEquals("Release plan", threads.meta(id)!!.title)
        assertEquals("Release plan", vm.state.value.chat!!.title)
    }

    @Test fun `an unnamed thread is named after its first message only, and a later rename sticks`() = runTest {
        val vm = newVm()
        val id = threadWithMessage(vm, "fix the typo in notes.txt")
        advanceUntilIdle()
        assertEquals("fix the typo in notes.txt", threads.meta(id)!!.title)
        vm.renameThread(id, "Typos")
        scripts += listOf(Message.assistant("ok again"))
        vm.send("and one more thing")
        advanceUntilIdle()
        assertEquals("Typos", threads.meta(id)!!.title)
    }

    @Test fun `renaming does not move a thread in the list`() = runTest {
        val vm = newVm()
        vm.newThread(); val a = vm.state.value.chat!!.threadId; vm.closeChat()
        vm.newThread(); val b = vm.state.value.chat!!.threadId; vm.closeChat()
        assertEquals(listOf(b, a), vm.state.value.threads.map { it.id })
        vm.renameThread(a, "Older but renamed")
        assertEquals(listOf(b, a), vm.state.value.threads.map { it.id })
    }

    // ---------- remote workspaces ----------

    /** Real threads do the SSH and HTTP work, so wait on real time while letting the test scheduler run. */
    private suspend fun TestScope.awaitUntil(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val start = System.nanoTime()
        while (!cond()) {
            advanceUntilIdle()
            if ((System.nanoTime() - start) / 1_000_000 > timeoutMs) fail("timed out waiting for $what")
            withContext(Dispatchers.Default) { delay(20) }
        }
    }

    private val runnerToken = "r-token-".repeat(6)

    /** A runner on localhost (plain http: certificate pinning is covered by the runner's own tests) and a machine entry for it. */
    private fun startRunner(name: String = "Test box"): RemoteEnvironment {
        // The loop for a machine's threads runs on the runner, so the runner gets the scripted model.
        val server = RunnerServer(
            runnerToken, tmp.newFolder("runner-root"), host = "127.0.0.1", port = 0,
            models = ModelFactory { ScriptedModel(scripts.removeFirst()).also { lastModel = it } },
        ).start()
        runner = server
        val env = RemoteEnvironment("env-1", name, "http://127.0.0.1:${server.boundPort}", "")
        environments.save(env)
        secrets.put(env.tokenSecretName, runnerToken)
        return env
    }

    private fun run(command: String) = callMessage(toolCall("run_command", "command" to command))

    /** Waits (in real time) until the runner itself says a run is over, whatever the phone is doing. */
    private suspend fun waitForRunner(env: RemoteEnvironment, thread: String) {
        val direct = RemoteRuns(env.url, runnerToken)
        val start = System.nanoTime()
        while (direct.poll(thread, 0)?.finished != true) {
            if ((System.nanoTime() - start) / 1_000_000 > 20_000) fail("the machine never finished the run")
            withContext(Dispatchers.Default) { delay(50) }
        }
    }

    @Test fun `a run on a machine survives the app being killed, and a new app picks it up where it is`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("kept.txt", "x"), Message.assistant("All done."))
        vm.send("write it")
        awaitUntil("approval") { vm.state.value.pendingApproval != null }

        vm.viewModelScope.cancel() // the app is killed with the machine waiting for an answer
        advanceUntilIdle()
        val direct = RemoteRuns(env.url, runnerToken)
        assertEquals("the run did not end with the app", RunStatus.WaitingApproval, direct.poll(id, 0)!!.status)
        assertEquals("still marked as running on the phone", RunState.Running, threads.meta(id)!!.runState)

        val restarted = newVm()
        awaitUntil("the list to flag it") { restarted.state.value.threadStatus[id] == ThreadStatus.NeedsApproval }
        restarted.openThread(id)
        assertEquals("write_file", restarted.state.value.pendingApproval?.toolName)
        restarted.respond(true)
        awaitUntil("finish") { !restarted.state.value.running }
        assertEquals("x", File(tmp.root, "runner-root/$id/kept.txt").readText())
        assertEquals("every message exactly once", listOf("user", "assistant", "tool", "assistant"), threads.messages(id).map { it.role })
        assertEquals("All done.", (restarted.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        assertNull(restarted.state.value.threadStatus[id])
    }

    @Test fun `a run that finishes while the app is gone shows as a new reply with the full transcript, saved once`() = runTest {
        val env = startRunner()
        val vm = newVm(initial = AppSettings(defaultModel = "test-model", alwaysAllow = true))
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(run("sleep 1 && echo hi > out.txt"), Message.assistant("Done."))
        vm.send("go")
        awaitUntil("the command to start") { vm.state.value.chat!!.items.any { it is ChatItem.ToolCall } }
        vm.viewModelScope.cancel() // killed while the command is still running
        advanceUntilIdle()

        waitForRunner(env, id) // the machine finishes on its own
        val restarted = newVm()
        awaitUntil("new reply") { restarted.state.value.threadStatus[id] == ThreadStatus.NewReply }
        assertEquals(listOf("user", "assistant", "tool", "assistant"), threads.messages(id).map { it.role })
        assertEquals("hi\n", File(tmp.root, "runner-root/$id/out.txt").readText())
        restarted.openThread(id)
        assertNull(restarted.state.value.threadStatus[id])
        assertEquals("Done.", (restarted.state.value.chat!!.items.last() as ChatItem.Assistant).text)
        assertFalse(restarted.state.value.running)
    }

    @Test fun `stop reaches the machine and ends the run there`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("never.txt", "x"), Message.assistant("never"))
        vm.send("write")
        awaitUntil("approval") { vm.state.value.pendingApproval != null }
        vm.stop()
        awaitUntil("stopped") { !vm.state.value.running }
        assertEquals(RunStatus.Stopped, RemoteRuns(env.url, runnerToken).poll(id, 0)!!.status)
        assertFalse(File(tmp.root, "runner-root/$id/never.txt").exists())
        vm.closeChat()
        assertEquals(ThreadStatus.Stopped, vm.state.value.threadStatus[id])
        val saved = threads.messages(id)
        assertEquals(saved.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }, saved.count { it.role == "tool" })
    }

    @Test fun `an older runner falls back to running the loop on the phone, with a note`() = runTest {
        val env = startRunner()
        runsHook = { e, token -> object : RemoteRuns(e.url, token) { override suspend fun version() = 1 } }
        val vm = newVm(initial = AppSettings(defaultModel = "test-model", alwaysAllow = true))
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(run("echo hi > f.txt"), Message.assistant("Done."))
        vm.send("go")
        awaitUntil("finish") { !vm.state.value.running }
        assertEquals("hi\n", File(tmp.root, "runner-root/$id/f.txt").readText())
        assertTrue(vm.state.value.error!!, vm.state.value.error!!.contains("older runner"))
        assertNull("the machine never hosted a run", RemoteRuns(env.url, runnerToken).poll(id, 0))
    }

    @Test fun `a machine that stops answering for a long time leaves the thread interrupted, not failed`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("a.txt", "x"), Message.assistant("done"))
        vm.send("write")
        awaitUntil("approval") { vm.state.value.pendingApproval != null }
        runner!!.stop() // the machine goes away
        vm.closeChat()
        awaitUntil("interrupted") { vm.state.value.threadStatus[id] == ThreadStatus.Interrupted }
        assertTrue(threads.meta(id)!!.lastError!!, threads.meta(id)!!.lastError!!.contains("Could not reach the machine"))
    }

    @Test fun `a thread left running whose machine has no such run any more is interrupted at startup`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        vm.closeChat()
        threads.setRun(id, RunState.Running) // as if the app was killed mid-run and the machine restarted since
        val restarted = newVm()
        awaitUntil("interrupted") { restarted.state.value.threadStatus[id] == ThreadStatus.Interrupted }
        assertTrue(threads.meta(id)!!.lastError!!.contains("no longer has this run"))
    }

    @Test fun `always allow reaches a run that is waiting on a machine`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("a.txt", "x"), Message.assistant("done"))
        vm.send("write")
        awaitUntil("approval") { vm.state.value.pendingApproval != null }
        vm.setAlwaysAllow(true)
        awaitUntil("finish") { !vm.state.value.running }
        assertEquals("x", File(tmp.root, "runner-root/$id/a.txt").readText())
    }

    @Test fun `with no machines a new thread goes straight on, with machines it asks where`() = runTest {
        val vm = newVm()
        vm.newThread()
        assertFalse(vm.state.value.workspacePickerOpen)
        assertEquals(Screen.Chat, vm.state.value.screen)
        vm.closeChat()

        startRunner()
        val withMachine = newVm()
        withMachine.newThread()
        assertTrue(withMachine.state.value.workspacePickerOpen)
        assertEquals(Screen.Threads, withMachine.state.value.screen)
        withMachine.dismissWorkspacePicker()
        assertFalse(withMachine.state.value.workspacePickerOpen)
    }

    @Test fun `with always allow saved from settings, a command on a machine runs without asking`() = runTest {
        val env = startRunner("Build box")
        val vm = newVm()
        vm.saveSettings(AppSettings(baseUrl = "https://ollama.com", defaultModel = "test-model", alwaysAllow = true), "k")
        vm.newThread()
        vm.chooseWorkspace("remote:${env.id}")
        val chat = vm.state.value.chat!!

        scripts += listOf(run("echo hello > out.txt && cat out.txt"), Message.assistant("Wrote out.txt."))
        vm.send("make out.txt")
        awaitUntil("run to finish") { !vm.state.value.running }
        assertNull(vm.state.value.pendingApproval)
        assertEquals("hello", File(tmp.root, "runner-root/${chat.threadId}/out.txt").readText().trim())
    }

    @Test fun `turning always allow on applies at once, is saved, and releases an approval that is waiting`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("hello.txt", "hi"), Message.assistant("Created hello.txt."))
        vm.send("make hello.txt")
        advanceUntilIdle()
        assertNotNull(vm.state.value.pendingApproval)

        vm.setAlwaysAllow(true) // no Save involved
        advanceUntilIdle()
        assertNull(vm.state.value.pendingApproval)
        assertEquals("hi", File(threads.workspace(id), "hello.txt").readText())
        assertTrue(vm.state.value.settings.alwaysAllow)
        assertTrue(settings.load().alwaysAllow)
    }

    @Test fun `a thread on a machine runs commands there after approval`() = runTest {
        val env = startRunner("Build box")
        val vm = newVm()
        vm.newThread()
        vm.chooseWorkspace("remote:${env.id}")
        val chat = vm.state.value.chat!!
        assertEquals("remote:${env.id}", chat.workspace)
        assertEquals("Build box", chat.workspaceLabel)

        scripts += listOf(run("echo hello > out.txt && cat out.txt"), Message.assistant("Wrote out.txt."))
        vm.send("make out.txt")
        awaitUntil("approval") { vm.state.value.pendingApproval != null }
        assertEquals("run_command", vm.state.value.pendingApproval!!.toolName)
        assertTrue(vm.state.value.pendingApproval!!.preview.startsWith("$ echo hello"))
        assertFalse("nothing ran before approval", File(tmp.root, "runner-root/${chat.threadId}/out.txt").exists())

        vm.respond(true)
        awaitUntil("finish") { !vm.state.value.running }
        val tool = vm.state.value.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single()
        assertEquals(ToolStatus.Done, tool.status)
        assertEquals("hello\n[exit code 0]", tool.output)
        assertEquals("hello\n[exit code 0]", threads.messages(chat.threadId).single { it.role == "tool" }.content)
        // the file is on the machine in this thread's folder, not on the phone
        assertEquals("hello\n", File(File(tmp.root, "runner-root"), "${chat.threadId}/out.txt").readText())
        assertFalse(File(threads.workspace(chat.threadId), "out.txt").exists())
    }

    @Test fun `the model is told it has a shell only on a machine`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread()
        vm.chooseWorkspace("remote:${env.id}")
        scripts += listOf(Message.assistant("ok"))
        vm.send("hi")
        awaitUntil("finish") { !vm.state.value.running }
        val remotePrompt = lastModel!!.received.first().first().content
        assertTrue(remotePrompt, remotePrompt.contains("real Linux shell"))
        vm.closeChat()

        vm.newThread(); vm.chooseWorkspace("device")
        scripts += listOf(Message.assistant("ok"))
        vm.send("hi")
        awaitUntil("finish") { !vm.state.value.running }
        assertFalse(lastModel!!.received.first().first().content.contains("real Linux shell"))
    }

    @Test fun `two threads on one machine get separate folders`() = runTest {
        val env = startRunner()
        val vm = newVm()
        val ids = (1..2).map { n ->
            vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
            val id = vm.state.value.chat!!.threadId
            scripts += listOf(run("echo thread$n > who.txt"), Message.assistant("done"))
            vm.send("write who")
            awaitUntil("approval $n") { vm.state.value.pendingApproval != null }
            vm.respond(true)
            awaitUntil("finish $n") { !vm.state.value.running }
            vm.closeChat()
            id
        }
        val root = File(tmp.root, "runner-root")
        assertEquals("thread1\n", File(root, "${ids[0]}/who.txt").readText())
        assertEquals("thread2\n", File(root, "${ids[1]}/who.txt").readText())
    }

    @Test fun `an unreachable machine is reported and the model is never called`() = runTest {
        val env = RemoteEnvironment("env-9", "Far box", "http://127.0.0.1:1", "")
        environments.save(env); secrets.put(env.tokenSecretName, runnerToken)
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        scripts += listOf(Message.assistant("should not be used"))
        vm.send("do something")
        awaitUntil("error") { vm.state.value.error != null && !vm.state.value.running }
        assertTrue(vm.state.value.error, vm.state.value.error!!.startsWith("Far box:") && vm.state.value.error!!.contains("could not reach"))
        assertEquals("the scripted reply was never consumed", 1, scripts.size)
    }

    @Test fun `a removed machine is reported on the next message`() = runTest {
        val env = startRunner()
        val vm = newVm()
        vm.newThread(); vm.chooseWorkspace("remote:${env.id}")
        vm.removeEnvironment(env.id)
        assertNull(secrets.get(env.tokenSecretName))
        assertTrue(vm.state.value.environmentMessage!!.contains("files stay on the machine"))
        vm.send("hello")
        awaitUntil("error") { vm.state.value.error != null && !vm.state.value.running }
        assertTrue(vm.state.value.error, vm.state.value.error!!.contains("machine was removed"))
    }

    @Test fun `testing a machine reports success and failure readably`() = runTest {
        val env = startRunner("Build box")
        val vm = newVm()
        vm.testEnvironment(env.id)
        awaitUntil("test result") { vm.state.value.environmentMessage?.contains("connected") == true }
        assertEquals("Build box: connected, 6 tools available", vm.state.value.environmentMessage)
        secrets.put(env.tokenSecretName, "wrong-token".repeat(4))
        vm.testEnvironment(env.id)
        awaitUntil("failure") { vm.state.value.environmentMessage?.contains("rejected") == true }
    }

    // ---------- setting a machine up ----------

    private class FakeMachine(val ask: HostKeyCheck?, val trusted: Boolean = true) : RemoteShell {
        val scripts = mutableListOf<String>()
        val uploads = mutableMapOf<String, String>()
        var closed = false
        var probe = "os=Ubuntu 24.04\nuid=0\nuser=root\napt=1\nsystemd=1\nsudo=0\n"
        override fun exec(script: String, root: Boolean, timeoutSeconds: Int): ExecResult {
            scripts += script
            return ExecResult(0, when {
                script.contains("echo \"uid=") -> probe
                script.contains("openssl req") -> "fingerprint=sha256 Fingerprint=" + "AB:".repeat(31) + "AB\n"
                script.contains("systemctl restart") -> "version=1\n"
                else -> ""
            })
        }
        override fun upload(content: ByteArray, remotePath: String, mode: String) { uploads[remotePath] = content.decodeToString() }
        override fun close() { closed = true }
    }

    private val form = SetupForm("My server", "203.0.113.7", 22, "root", SshAuth.Password("hunter2-very-secret"), 8443)

    private fun connectsTo(machine: (HostKeyCheck) -> FakeMachine) {
        connectHook = { _, _, check ->
            if (!check.trust("203.0.113.7", HostKey("ssh-ed25519", "SHA256:abc"))) throw SshException("Setup stopped: the server's host key was not trusted.")
            machine(check)
        }
    }

    @Test fun `setting up a machine asks about the host key, installs, saves the machine and drops the credentials`() = runTest {
        val machine = FakeMachine(null)
        connectsTo { machine }
        val env = startRunner("ignored") // gives the phone-side check a real runner to reach
        environments.remove(env.id)
        toolboxHook = { _, _, ws -> RemoteToolbox("http://127.0.0.1:${runner!!.boundPort}", runnerToken, ws) }
        val vm = newVm()
        vm.openRemoteSetup()
        vm.startRemoteSetup(form)
        awaitUntil("host key prompt") { vm.state.value.setup.hostKeyPrompt != null }
        assertEquals("SHA256:abc", vm.state.value.setup.hostKeyPrompt!!.fingerprint)
        assertTrue("nothing runs before the key is trusted", machine.scripts.isEmpty())

        vm.answerHostKey(true)
        awaitUntil("setup to finish") { vm.state.value.setup.finished }
        val setup = vm.state.value.setup
        assertNull(setup.error)
        assertNull("the phone could reach it", setup.warning)
        assertTrue(setup.log.any { it.startsWith("Installing") })

        val saved = environments.list().single()
        assertEquals("My server", saved.name)
        assertEquals("https://203.0.113.7:8443", saved.url)
        assertEquals("ab".repeat(32), saved.certSha256)
        val token = secrets.get(saved.tokenSecretName)!!
        assertTrue(token.length == 64)
        assertTrue(machine.uploads.values.any { it.contains("RUNNER_TOKEN=$token") })
        assertTrue("the ssh session was closed", machine.closed)
        assertEquals(listOf(saved), vm.state.value.environments)

        // nothing from the login is kept anywhere
        assertFalse(vm.state.value.toString().contains("hunter2"))
        assertFalse(form.toString().contains("hunter2"))
        assertTrue(listOf("api-key:https://ollama.com", saved.tokenSecretName).containsAll(secretNames()))
    }

    private fun secretNames(): List<String> = listOf("api-key:https://ollama.com", "remote-token:${environments.list().firstOrNull()?.id}").filter { secrets.get(it) != null }

    @Test fun `declining the host key stops setup before anything is installed`() = runTest {
        val machine = FakeMachine(null)
        connectsTo { machine }
        val vm = newVm()
        vm.openRemoteSetup()
        vm.startRemoteSetup(form)
        awaitUntil("host key prompt") { vm.state.value.setup.hostKeyPrompt != null }
        vm.answerHostKey(false)
        awaitUntil("error") { vm.state.value.setup.error != null }
        assertTrue(vm.state.value.setup.error!!, vm.state.value.setup.error!!.contains("not trusted"))
        assertTrue(machine.scripts.isEmpty() && machine.uploads.isEmpty())
        assertTrue(environments.list().isEmpty())
        assertFalse(vm.state.value.setup.running)
    }

    @Test fun `an unsupported machine is explained and nothing is saved`() = runTest {
        val machine = FakeMachine(null).apply { probe = "os=Alpine\nuid=0\nuser=root\napt=0\nsystemd=0\nsudo=0\n" }
        connectsTo { machine }
        val vm = newVm()
        vm.startRemoteSetup(form)
        awaitUntil("prompt") { vm.state.value.setup.hostKeyPrompt != null }
        vm.answerHostKey(true)
        awaitUntil("error") { vm.state.value.setup.error != null }
        assertTrue(vm.state.value.setup.error!!.contains("Debian or Ubuntu with systemd"))
        assertTrue(environments.list().isEmpty())
        assertTrue(machine.closed)
    }

    @Test fun `if the phone cannot reach the new machine the setup still counts but warns about the firewall`() = runTest {
        connectsTo { FakeMachine(null) }
        val vm = newVm() // default hook points at https://203.0.113.7:8443, which nothing answers
        vm.startRemoteSetup(form)
        awaitUntil("prompt") { vm.state.value.setup.hostKeyPrompt != null }
        vm.answerHostKey(true)
        awaitUntil("done", timeoutMs = 60_000) { vm.state.value.setup.finished }
        assertEquals(1, environments.list().size)
        assertTrue(vm.state.value.setup.warning!!, vm.state.value.setup.warning!!.contains("firewall") && vm.state.value.setup.warning!!.contains("8443"))
    }

    @Test fun `leaving setup while it waits for the host key cancels it`() = runTest {
        val machine = FakeMachine(null)
        connectsTo { machine }
        val vm = newVm()
        vm.openRemoteSetup()
        vm.startRemoteSetup(form)
        awaitUntil("prompt") { vm.state.value.setup.hostKeyPrompt != null }
        vm.closeRemoteSetup()
        awaitUntil("stopped") { !vm.state.value.setup.running }
        assertEquals(Screen.Settings, vm.state.value.screen)
        assertTrue(machine.scripts.isEmpty() && environments.list().isEmpty())
    }

    // ---------- DigitalOcean ----------

    private val doToken = "dop_v1_" + "a".repeat(40)
    private fun reachableRunnerHook() { toolboxHook = { _, _, ws -> RemoteToolbox("http://127.0.0.1:${runner!!.boundPort}", runnerToken, ws) } }

    @Test fun `connecting with a token loads regions and sizes and keeps the token`() = runTest {
        val vm = newVm()
        vm.openDigitalOcean()
        assertFalse(vm.state.value.digitalOcean.hasSavedToken)
        vm.connectDigitalOcean("  ")
        assertTrue(vm.state.value.digitalOcean.error!!.contains("Paste"))
        vm.connectDigitalOcean(" $doToken ")
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        val d = vm.state.value.digitalOcean
        assertEquals(listOf("New York 3", "San Francisco 3"), d.regions.map { it.name }) // sorted, unavailable ones dropped
        assertEquals(3, d.sizes.size)
        assertEquals(doToken, secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
        assertEquals(doToken, digitalOcean.tokens.last())
    }

    @Test fun `a rejected token is explained and not saved`() = runTest {
        digitalOcean.listError = DigitalOceanException("DigitalOcean did not accept that token. Check that it is current and copied completely.", 401)
        val vm = newVm()
        vm.openDigitalOcean()
        vm.connectDigitalOcean("wrong")
        awaitUntil("error") { vm.state.value.digitalOcean.error != null }
        assertTrue(vm.state.value.digitalOcean.error!!.contains("did not accept that token"))
        assertFalse(vm.state.value.digitalOcean.connected)
        assertNull(secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
    }

    @Test fun `a token missing permissions is explained before anything is created and is not saved`() = runTest {
        digitalOcean.missing = listOf("image read", "vpc read")
        val vm = newVm()
        vm.openDigitalOcean()
        vm.connectDigitalOcean(doToken)
        awaitUntil("explained") { vm.state.value.digitalOcean.error != null }
        val d = vm.state.value.digitalOcean
        assertFalse(d.connected)
        assertTrue(d.error!!, d.error!!.contains("image read, vpc read") && d.error!!.contains("snapshots and VPCs"))
        assertNull(secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
        assertNull("nothing was created", digitalOcean.created)
        // fixing the token and trying again works
        digitalOcean.missing = emptyList()
        vm.connectDigitalOcean(doToken)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        assertEquals(doToken, secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
    }

    @Test fun `a saved token that lost permissions is caught when the screen opens`() = runTest {
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, doToken)
        digitalOcean.missing = listOf("image read")
        val vm = newVm()
        vm.openDigitalOcean()
        awaitUntil("explained") { vm.state.value.digitalOcean.error != null }
        assertFalse(vm.state.value.digitalOcean.connected)
        assertTrue(vm.state.value.digitalOcean.hasSavedToken) // so "Forget the saved token" is offered
    }

    @Test fun `a saved token is used straight away and can be forgotten`() = runTest {
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, doToken)
        val vm = newVm()
        vm.openDigitalOcean()
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        assertTrue(vm.state.value.digitalOcean.hasSavedToken)
        vm.forgetDigitalOceanToken()
        assertNull(secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
        assertFalse(vm.state.value.digitalOcean.connected)
    }

    private fun readyToCreate(vm: AppViewModel, machine: RemoteShell? = FakeMachine(null)) {
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, doToken)
        doMachine = machine
        vm.openDigitalOcean()
    }

    @Test fun `creating a machine saves it with its provider details and keeps the droplet`() = runTest {
        startRunner("ignored").also { environments.remove(it.id) }
        reachableRunnerHook()
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        vm.createDigitalOceanMachine("My Box!", "nyc3", "s-1vcpu-2gb")
        awaitUntil("finished") { vm.state.value.digitalOcean.finished }
        val d = vm.state.value.digitalOcean
        assertNull(d.error); assertNull(d.warning)
        assertEquals(listOf("my-box", "nyc3", "s-1vcpu-2gb", "ubuntu-24-04-x64"), digitalOcean.created)
        val env = environments.list().single()
        assertEquals("My Box!", env.name)
        assertEquals("digitalocean", env.provider)
        assertEquals("77", env.providerId)
        assertEquals(12.0, env.monthlyUsd!!, 0.0)
        assertEquals("https://203.0.113.77:8443", env.url)
        assertTrue(env.isDigitalOcean)
        assertTrue(secrets.get(env.tokenSecretName)!!.length == 64)
        assertEquals("the account token is kept so the machine can be deleted later", doToken, secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
        assertTrue("a good setup keeps the droplet", digitalOcean.deleted.isEmpty())
        assertEquals(listOf(env), vm.state.value.environments)
    }

    @Test fun `a failed setup deletes the droplet and tells the person`() = runTest {
        val vm = newVm()
        readyToCreate(vm, FakeMachine(null).apply { probe = "os=Alpine\nuid=1000\nuser=setup\napt=0\nsystemd=0\nsudo=1\n" })
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("error") { vm.state.value.digitalOcean.error != null }
        assertTrue(vm.state.value.digitalOcean.error!!, vm.state.value.digitalOcean.error!!.contains("deleted again, so it will not be billed"))
        assertEquals(listOf(77L), digitalOcean.deleted)
        assertTrue(environments.list().isEmpty())
        assertFalse(vm.state.value.digitalOcean.creating)
        // the failure stays on screen with its log until the person goes back, instead of vanishing into the form
        assertTrue(vm.state.value.digitalOcean.failed)
        assertTrue(vm.state.value.digitalOcean.log.any { it.startsWith("Machine created (droplet 77)") })
        vm.dismissDigitalOceanFailure()
        assertFalse(vm.state.value.digitalOcean.failed)
        assertNull(vm.state.value.digitalOcean.error)
        assertTrue(vm.state.value.digitalOcean.log.isEmpty())
        assertTrue("and the options are still there", vm.state.value.digitalOcean.connected)
    }

    @Test fun `a droplet that could not be deleted is remembered and can be deleted later`() = runTest {
        val vm = newVm()
        readyToCreate(vm, FakeMachine(null).apply { probe = "os=Alpine\nuid=1000\nuser=setup\napt=0\nsystemd=0\nsudo=1\n" })
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        digitalOcean.deleteError = java.io.IOException("network down")
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("failed") { vm.state.value.digitalOcean.failed }
        assertEquals(listOf(77L), orphans.list())
        assertEquals(listOf(77L), vm.state.value.orphanDroplets)
        assertTrue(vm.state.value.digitalOcean.error!!.contains("droplet 77"))
        // a restart still knows about it
        assertEquals(listOf(77L), newVm().state.value.orphanDroplets)
        digitalOcean.deleteError = null
        vm.deleteOrphan(77)
        awaitUntil("orphan gone") { vm.state.value.orphanDroplets.isEmpty() }
        assertTrue(orphans.list().isEmpty())
    }

    @Test fun `an unexpected error is reported on screen instead of crashing the app`() = runTest {
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        digitalOcean.createThrows = NoSuchMethodError("java.util.Base64.getEncoder")
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("failed") { vm.state.value.digitalOcean.failed }
        assertTrue(vm.state.value.digitalOcean.error!!, vm.state.value.digitalOcean.error!!.contains("java.util.Base64.getEncoder"))
        assertFalse(vm.state.value.digitalOcean.creating)
        digitalOcean.createThrows = IllegalStateException() // no message at all: the kind of error is still named
        vm.dismissDigitalOceanFailure()
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("failed again") { vm.state.value.digitalOcean.failed }
        assertTrue(vm.state.value.digitalOcean.error!!, vm.state.value.digitalOcean.error!!.contains("IllegalStateException"))
    }

    @Test fun `creating never fails silently`() = runTest {
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        vm.createDigitalOceanMachine("box", "nyc3", "s-9vcpu-nothing")
        assertTrue(vm.state.value.digitalOcean.error!!, vm.state.value.digitalOcean.error!!.contains("not available any more"))
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, null) // e.g. the keystore could not decrypt it
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        assertTrue(vm.state.value.digitalOcean.error!!, vm.state.value.digitalOcean.error!!.contains("could not be read"))
        assertNull(digitalOcean.created)
    }

    @Test fun `a crash from last time is shown once and can be dismissed`() = runTest {
        crashText = "2026-11-29 12:00:00 UTC\nThread: main\njava.lang.RuntimeException: boom"
        val vm = newVm()
        assertEquals(crashText, vm.state.value.crash)
        vm.dismissCrash()
        assertNull(vm.state.value.crash)
        assertNull("it is gone for good, not shown again next launch", crashText)
        assertNull(newVm().state.value.crash)
    }

    @Test fun `the log tells the story of a failed creation, with the stack trace and without the token`() = runTest {
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        digitalOcean.createThrows = IllegalStateException("DigitalOcean said no for token $doToken")
        vm.createDigitalOceanMachine("My box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("failed") { vm.state.value.digitalOcean.failed }
        val text = appLog.text()
        assertTrue(text, text.contains("opened the DigitalOcean screen") && text.contains("loaded 2 regions and 3 sizes"))
        assertTrue(text, text.contains("create pressed: name=\"My box\" region=nyc3 size=s-1vcpu-2gb"))
        assertTrue(text, text.contains("Generating one-time keys") && text.contains("creating the machine failed"))
        assertTrue("includes where it failed", text.contains("java.lang.IllegalStateException"))
        assertFalse("the token must never reach the log", text.contains(doToken))
    }

    @Test fun `the log records a successful machine without any secrets`() = runTest {
        startRunner("ignored").also { environments.remove(it.id) }
        reachableRunnerHook()
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("finished") { vm.state.value.digitalOcean.finished }
        val text = appLog.text()
        assertTrue(text, text.contains("machine saved: box at https://203.0.113.77:8443 (droplet 77)"))
        assertFalse(text.contains(doToken))
        assertFalse(text.contains(secrets.get(environments.list().single().tokenSecretName)!!))
    }

    @Test fun `a crash from last time is written into the log at startup`() = runTest {
        crashText = "2026-11-29 12:00:00 UTC\nThread: main\njava.lang.RuntimeException: boom"
        newVm()
        assertTrue(appLog.text(), appLog.text().contains("the previous run crashed") && appLog.text().contains("RuntimeException: boom"))
    }

    @Test fun `the log can be exported with a header and cleared`() = runTest {
        val vm = newVm()
        val shared = vm.exportLogFile("App 1.0, Android 14")!!
        assertEquals("share.log", shared.name)
        assertTrue(shared.readText().startsWith("Kamal log\nApp 1.0, Android 14\n\n"))
        assertTrue(shared.readText().contains("started;"))
        vm.clearLog()
        assertEquals("", appLog.text())
    }

    @Test fun `cancelling while the machine starts deletes it`() = runTest {
        val vm = newVm()
        readyToCreate(vm)
        awaitUntil("connected") { vm.state.value.digitalOcean.connected }
        digitalOcean.polls = -1_000_000 // never becomes active
        slowSleep = true               // so setup is genuinely parked waiting when we cancel
        vm.createDigitalOceanMachine("box", "nyc3", "s-1vcpu-2gb")
        awaitUntil("waiting") { digitalOcean.created != null && digitalOcean.polls > -1_000_000 }
        assertTrue("still waiting, not finished on its own", digitalOcean.deleted.isEmpty() && vm.state.value.digitalOcean.creating)
        vm.cancelDigitalOceanSetup()
        awaitUntil("deleted") { digitalOcean.deleted.isNotEmpty() }
        assertEquals(listOf(77L), digitalOcean.deleted)
        assertFalse(vm.state.value.digitalOcean.creating)
        assertTrue(environments.list().isEmpty())
    }

    private fun doEnvironment(): RemoteEnvironment {
        val env = RemoteEnvironment("do-env", "Cloud box", "https://203.0.113.77:8443", "ab".repeat(32), "digitalocean", "77", 12.0)
        environments.save(env); secrets.put(env.tokenSecretName, runnerToken)
        return env
    }

    @Test fun `deleting a machine destroys the droplet and forgets it`() = runTest {
        val env = doEnvironment()
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, doToken)
        val vm = newVm()
        vm.deleteMachine(env.id)
        awaitUntil("deleted") { vm.state.value.environments.isEmpty() }
        assertEquals(listOf(77L), digitalOcean.deleted)
        assertNull(secrets.get(env.tokenSecretName))
        assertTrue(vm.state.value.environmentMessage!!.contains("will not be billed any more"))
    }

    @Test fun `if the droplet cannot be deleted the machine stays listed and the person is told how to stop the charges`() = runTest {
        val env = doEnvironment()
        secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, doToken)
        digitalOcean.deleteError = DigitalOceanException("That token is not allowed to do this.", 403)
        val vm = newVm()
        vm.deleteMachine(env.id)
        awaitUntil("message") { vm.state.value.environmentMessage?.contains("was not deleted") == true }
        assertEquals(listOf(env), environments.list())
        assertTrue(vm.state.value.environmentMessage!!, vm.state.value.environmentMessage!!.contains("delete droplet 77"))
    }

    @Test fun `deleting without the account token explains what to do and changes nothing`() = runTest {
        val env = doEnvironment()
        val vm = newVm()
        vm.deleteMachine(env.id)
        assertTrue(vm.state.value.environmentMessage!!.contains("delete droplet 77"))
        assertTrue(digitalOcean.deleted.isEmpty())
        assertEquals(listOf(env), environments.list())
    }

    @Test fun `removing a digitalocean machine from the app warns that it keeps billing`() = runTest {
        val env = doEnvironment()
        val vm = newVm()
        vm.removeEnvironment(env.id)
        assertTrue(vm.state.value.environmentMessage!!, vm.state.value.environmentMessage!!.contains("still billed"))
        assertTrue(digitalOcean.deleted.isEmpty())
    }

    @Test fun `deleting an ordinary machine only removes it from the app`() = runTest {
        val env = startRunner("Own box")
        val vm = newVm()
        vm.deleteMachine(env.id)
        assertTrue(vm.state.value.environments.isEmpty())
        assertTrue(digitalOcean.deleted.isEmpty())
    }
}

private class FakeDigitalOcean : DigitalOceanApi {
    var listError: DigitalOceanException? = null
    var createThrows: Throwable? = null
    var missing: List<String> = emptyList()
    var deleteError: Exception? = null
    var created: List<String>? = null
    val deleted = mutableListOf<Long>()
    val tokens = mutableListOf<String>()
    var polls = 0

    override suspend fun regions(): List<DoRegion> {
        listError?.let { throw it }
        return listOf(DoRegion("sfo3", "San Francisco 3", true), DoRegion("nyc3", "New York 3", true), DoRegion("gone1", "Gone", false))
    }
    override suspend fun missingPermissions(): List<String> = missing
    override suspend fun sizes(): List<DoSize> = listOf(
        DoSize("s-1vcpu-1gb", 1024, 1, 25, 6.0, 0.009, listOf("nyc3"), true),
        DoSize("s-1vcpu-2gb", 2048, 1, 50, 12.0, 0.018, listOf("nyc3", "sfo3"), true),
        DoSize("s-2vcpu-4gb", 4096, 2, 80, 24.0, 0.036, listOf("nyc3"), true),
    )
    override suspend fun createDroplet(name: String, region: String, size: String, image: String, userData: String): DoDroplet {
        createThrows?.let { throw it }
        created = listOf(name, region, size, image)
        return DoDroplet(77, name, "new", null)
    }
    override suspend fun droplet(id: Long): DoDroplet = if (++polls < 2) DoDroplet(id, "x", "new", null) else DoDroplet(id, "x", "active", "203.0.113.77")
    override suspend fun deleteDroplet(id: Long) {
        deleted += id
        deleteError?.let { throw it }
    }
}