package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.RemoteToolbox
import com.barelyhuman.mobileollama.agent.ToolStatus
import com.barelyhuman.mobileollama.agent.eval.ScriptedModel
import com.barelyhuman.mobileollama.agent.eval.callMessage
import com.barelyhuman.mobileollama.agent.eval.toolCall
import com.barelyhuman.mobileollama.agent.thread.FileThreadStore
import com.barelyhuman.mobileollama.bootstrap.ExecResult
import com.barelyhuman.mobileollama.bootstrap.HostKeyCheck
import com.barelyhuman.mobileollama.bootstrap.HostKey
import com.barelyhuman.mobileollama.bootstrap.RemoteShell
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.bootstrap.SshException
import com.barelyhuman.mobileollama.bootstrap.SshTarget
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.InMemoryRemoteEnvironmentStore
import com.barelyhuman.mobileollama.data.RemoteEnvironment
import com.barelyhuman.mobileollama.runner.RunnerServer
import com.barelyhuman.mobileollama.data.InMemorySecretStore
import com.barelyhuman.mobileollama.data.InMemorySettingsStore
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

    @Before fun stores() {
        threads = FileThreadStore(File(tmp.root, "threads"))
        settings = InMemorySettingsStore(AppSettings(defaultModel = "test-model"))
        secrets = InMemorySecretStore().also { it.put(cloud.secretName, "k") }
    }
    private val environments = InMemoryRemoteEnvironmentStore()
    private var connectHook: (SshTarget, SshAuth, HostKeyCheck) -> RemoteShell = { _, _, _ -> throw SshException("no machine") }
    private var toolboxHook: (RemoteEnvironment, String, String) -> RemoteToolbox = { env, token, ws -> RemoteToolbox(env.url, token, ws, env.certSha256.ifBlank { null }) }
    private var runner: RunnerServer? = null
    private var lastModel: ScriptedModel? = null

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
            modelFactory = { _, _, _ -> ScriptedModel(scripts.removeFirst()).also { lastModel = it } as ModelClient },
            listModels = { _, _ -> models },
            environments = environments,
            runnerDist = { "dist".toByteArray() },
            sshConnect = { t, a, c -> connectHook(t, a, c) },
            remoteToolbox = { env, token, ws -> toolboxHook(env, token, ws) },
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

    @Test fun `leaving a chat mid-approval stops the run and keeps a valid transcript`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("late.txt", "x"), Message.assistant("never reached"))
        vm.send("write")
        advanceUntilIdle()
        assertNotNull(vm.state.value.pendingApproval)

        vm.closeChat()
        advanceUntilIdle()
        assertFalse(vm.state.value.running)
        assertNull(vm.state.value.pendingApproval)
        assertFalse(File(threads.workspace(id), "late.txt").exists())
        val saved = threads.messages(id)
        val calls = saved.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }
        assertEquals(calls, saved.count { it.role == "tool" })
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
        val server = RunnerServer(runnerToken, tmp.newFolder("runner-root"), host = "127.0.0.1", port = 0).start()
        runner = server
        val env = RemoteEnvironment("env-1", name, "http://127.0.0.1:${server.boundPort}", "")
        environments.save(env)
        secrets.put(env.tokenSecretName, runnerToken)
        return env
    }

    private fun run(command: String) = callMessage(toolCall("run_command", "command" to command))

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
        assertTrue(vm.state.value.error, vm.state.value.error!!.startsWith("Far box:") && vm.state.value.error!!.contains("unreachable"))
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
}
