package com.barelyhuman.kamal.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.barelyhuman.kamal.agent.AgentConfig
import com.barelyhuman.kamal.agent.AgentEvent
import com.barelyhuman.kamal.agent.AgentLoop
import com.barelyhuman.kamal.agent.AppSettings
import com.barelyhuman.kamal.agent.Approver
import com.barelyhuman.kamal.agent.Args
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.Decision
import com.barelyhuman.kamal.agent.DefaultPrompt
import com.barelyhuman.kamal.agent.FinishReason
import com.barelyhuman.kamal.agent.Message
import com.barelyhuman.kamal.agent.RemoteToolbox
import com.barelyhuman.kamal.agent.ToolException
import com.barelyhuman.kamal.agent.ModelClient
import com.barelyhuman.kamal.agent.ModelInfo
import com.barelyhuman.kamal.agent.OllamaModelClient
import com.barelyhuman.kamal.agent.PermissionPolicy
import com.barelyhuman.kamal.agent.Tool
import com.barelyhuman.kamal.agent.ToolRegistry
import com.barelyhuman.kamal.agent.ToolStatus
import com.barelyhuman.kamal.agent.Workspace
import com.barelyhuman.kamal.agent.fileTools
import com.barelyhuman.kamal.agent.memoryTools
import com.barelyhuman.kamal.agent.rebuildItems
import com.barelyhuman.kamal.agent.summarizeArgs
import com.barelyhuman.kamal.agent.thread.DEVICE_WORKSPACE
import com.barelyhuman.kamal.agent.thread.FileThreadStore
import com.barelyhuman.kamal.agent.thread.REMOTE_PREFIX
import com.barelyhuman.kamal.agent.thread.RunState
import com.barelyhuman.kamal.agent.thread.ThreadMeta
import com.barelyhuman.kamal.agent.titleFrom
import com.barelyhuman.kamal.agent.toolStatusFor
import com.barelyhuman.kamal.bootstrap.HostKey
import com.barelyhuman.kamal.bootstrap.HostKeyCheck
import com.barelyhuman.kamal.bootstrap.RemoteShell
import com.barelyhuman.kamal.bootstrap.RunnerBootstrapper
import com.barelyhuman.kamal.bootstrap.RunnerInstall
import com.barelyhuman.kamal.bootstrap.SshAuth
import com.barelyhuman.kamal.bootstrap.SshShell
import com.barelyhuman.kamal.bootstrap.SshTarget
import com.barelyhuman.kamal.bootstrap.digitalocean.DigitalOceanApi
import com.barelyhuman.kamal.bootstrap.digitalocean.DigitalOceanClient
import com.barelyhuman.kamal.bootstrap.digitalocean.DropletSetup
import com.barelyhuman.kamal.bootstrap.digitalocean.DropletSpec
import com.barelyhuman.kamal.bootstrap.BootstrapException
import com.barelyhuman.kamal.bootstrap.SshException
import com.barelyhuman.kamal.data.AppLog
import com.barelyhuman.kamal.data.Backend
import com.barelyhuman.kamal.data.PrefsRemoteEnvironmentStore
import com.barelyhuman.kamal.data.InMemoryOrphanDropletStore
import com.barelyhuman.kamal.data.OrphanDropletStore
import com.barelyhuman.kamal.data.PrefsOrphanDropletStore
import com.barelyhuman.kamal.data.RemoteEnvironment
import com.barelyhuman.kamal.data.RemoteEnvironmentStore
import com.barelyhuman.kamal.data.KeystoreSecretStore
import com.barelyhuman.kamal.data.PrefsSettingsStore
import com.barelyhuman.kamal.data.SecretStore
import com.barelyhuman.kamal.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.UUID
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Everything the ViewModel needs from outside, so tests can run it on the JVM with a scripted model. */
class AppDeps(
    val threads: FileThreadStore,
    val settings: SettingsStore,
    val secrets: SecretStore,
    val modelFactory: (settings: AppSettings, model: String, apiKey: String?) -> ModelClient,
    val listModels: suspend (settings: AppSettings, apiKey: String?) -> List<ModelInfo>,
    val environments: RemoteEnvironmentStore,
    /** The runner program that setup uploads to a new machine. */
    val runnerDist: () -> ByteArray,
    /** Opens an SSH session. Only used while setting up a machine. */
    val sshConnect: (SshTarget, SshAuth, HostKeyCheck) -> RemoteShell,
    /** A client for one thread's folder on a remote machine. */
    val remoteToolbox: (env: RemoteEnvironment, token: String, workspaceId: String) -> RemoteToolbox,
    /** The DigitalOcean API for an account token. */
    val digitalOcean: (token: String) -> DigitalOceanApi,
    /** Creates a machine and turns it into a workspace. */
    val dropletSetup: (api: DigitalOceanApi, dist: ByteArray, onUndeleted: (Long) -> Unit) -> DropletSetup,
    /** Machines that could not be deleted and may still be billing. */
    val orphans: OrphanDropletStore = InMemoryOrphanDropletStore(),
    /** Why the app crashed last time, if it did. */
    val crashReport: () -> String? = { null },
    val clearCrashReport: () -> Unit = {},
    val log: AppLog? = null,
) {
    companion object {
        fun production(context: Context): AppDeps {
            val app = context.applicationContext as android.app.Application
            val crashes = com.barelyhuman.kamal.KamalApp.crashReporter(app)
            val secrets = KeystoreSecretStore(context)
            val log = AppLog(File(context.filesDir, "logs/app.log"), knownSecrets = {
                listOfNotNull(secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET))
            })
            return AppDeps(
            threads = FileThreadStore(File(context.filesDir, "threads")),
            settings = PrefsSettingsStore(context),
            secrets = secrets,
            modelFactory = { s, model, key -> OllamaModelClient(s.baseUrl, model, key, s.modelOptions()) },
            listModels = { s, key -> OllamaModelClient(s.baseUrl, "", key).listModels() },
            environments = PrefsRemoteEnvironmentStore(context),
            runnerDist = { context.assets.open(RUNNER_ASSET).use { it.readBytes() } },
            sshConnect = { target, auth, check -> SshShell.connect(target, auth, check) },
            remoteToolbox = { env, token, workspaceId -> RemoteToolbox(env.url, token, workspaceId, env.certSha256.ifBlank { null }) },
            digitalOcean = { token -> DigitalOceanClient(token) },
            dropletSetup = { api, dist, onUndeleted -> DropletSetup(api, dist, connect = { target, auth, check -> SshShell.connect(target, auth, check) }, onUndeleted = onUndeleted) },
            orphans = PrefsOrphanDropletStore(context),
            crashReport = crashes::pending,
            clearCrashReport = crashes::clear,
            log = log,
        )
        }
    }
}

/** The runner program inside the APK. See app/build.gradle.kts for why it is not named *.gz. */
const val RUNNER_ASSET = "runner-dist.bin"

const val MAX_TITLE = 80

private const val DEFAULT_TITLE = "New thread"

class AppViewModel(
    private val deps: AppDeps,
    private val runDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** SSH setup blocks on the network and on the person confirming a host key, so it gets real threads. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel(), AppActions {
    private val ids = AtomicLong()
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** One record per thread with a run in progress. A run goes on when the person leaves the chat. */
    private class ThreadRun {
        var job: Job? = null
        @Volatile var approval: CompletableDeferred<Decision>? = null
        @Volatile var pending: PendingApproval? = null
        /** True while the last item is an assistant message still receiving deltas. */
        @Volatile var streaming = false
        /** The thread's live chat items; the open chat mirrors them, and reopening the thread starts from them. */
        @Volatile var items: List<ChatItem> = emptyList()
        /** Why the run ended badly, if it did. */
        @Volatile var failure: String? = null
    }
    private val runs = java.util.concurrent.ConcurrentHashMap<String, ThreadRun>()
    private var setupJob: Job? = null
    private var doJob: Job? = null
    private var hostKeyAnswer: CompletableDeferred<Boolean>? = null
    @Volatile private var setupShell: RemoteShell? = null
    /** Workspace chosen for the thread about to be created (while the model picker is open). */
    @Volatile private var pendingWorkspace = DEVICE_WORKSPACE

    /** Transcript of the open thread, sent back to the model each turn (the loop adds the system prompt). */
    @Volatile private var history = listOf<Message>()
    @Volatile private var activeThread: String? = null

    private fun log(tag: String, message: String) { deps.log?.add(tag, message) }
    private fun logError(tag: String, message: String, e: Throwable) { deps.log?.error(tag, message, e) }

    private fun initialState(): UiState {
        deps.threads.interruptRunning() // a run cannot have survived the process ending
        val settings = deps.settings.load().coerced()
        return UiState(
            settings = settings,
            apiKey = deps.secrets.get(Backend(settings.baseUrl).secretName).orEmpty(),
            threads = deps.threads.list(),
            threadStatus = deps.threads.list().mapNotNull { m -> statusOf(m, null)?.let { m.id to it } }.toMap(),
            environments = deps.environments.list(),
            orphanDroplets = deps.orphans.list(),
            crash = deps.crashReport(),
        ).also { st ->
            log("app", "started; ${st.environments.size} machine(s), ${st.threads.size} thread(s)")
            st.crash?.let { log("crash", "the previous run crashed:\n$it") }
        }
    }

    // --- threads ---

    override fun newThread() {
        if (_state.value.environments.isNotEmpty()) {
            _state.update { it.copy(workspacePickerOpen = true, error = null) }
        } else {
            beginThread(DEVICE_WORKSPACE)
        }
    }

    override fun chooseWorkspace(workspace: String) {
        _state.update { it.copy(workspacePickerOpen = false) }
        beginThread(workspace)
    }

    override fun dismissWorkspacePicker() = _state.update { it.copy(workspacePickerOpen = false) }

    private fun beginThread(workspace: String) {
        val s = _state.value
        if (s.needsKey) {
            _state.update { it.copy(screen = Screen.Settings, settingsMessage = "Add your API key to start a thread.") }
            return
        }
        pendingWorkspace = workspace
        if (s.settings.defaultModel.isNotBlank()) createThread(s.settings.defaultModel) else {
            _state.update { it.copy(modelPickerOpen = true, error = null) }
            loadModels(s.settings, s.apiKey) { msg -> _state.update { it.copy(error = msg) } }
        }
    }

    override fun createThread(model: String) {
        val s = _state.value
        val meta = deps.threads.create(model, s.settings.baseUrl, DEFAULT_TITLE, pendingWorkspace)
        pendingWorkspace = DEVICE_WORKSPACE
        _state.update { it.copy(modelPickerOpen = false) }
        open(meta)
    }

    override fun dismissModelPicker() = _state.update { it.copy(modelPickerOpen = false) }

    override fun openThread(id: String) {
        deps.threads.meta(id)?.let(::open)
    }

    private fun open(meta: ThreadMeta) {
        activeThread = meta.id
        history = deps.threads.messages(meta.id)
        val run = runs[meta.id]
        val note = noteFor(meta)
        deps.threads.markSeen(meta.id)
        val chat = ChatState(
            threadId = meta.id,
            title = meta.title,
            model = meta.model,
            // A run still going on keeps its live items (a half-streamed reply, a tool still running).
            items = run?.items ?: rebuildItems(history) { ids.incrementAndGet() },
            notes = deps.threads.memory(meta.id).read(),
            workspace = meta.workspace,
            workspaceLabel = workspaceLabel(meta.workspace),
        )
        _state.update { it.copy(screen = Screen.Chat, chat = chat, error = note) }
        publish()
    }

    /** What to tell the person about how the thread's last run ended, shown once when they open it. */
    private fun noteFor(meta: ThreadMeta): String? = when (meta.runState) {
        RunState.Failed -> meta.lastError ?: "The last run failed."
        RunState.Stopped -> "You stopped the last run."
        RunState.Interrupted -> "The last run was interrupted when the app closed. Send a message to continue."
        else -> null
    }

    private fun statusOf(meta: ThreadMeta, run: ThreadRun?): ThreadStatus? = when {
        run?.pending != null -> ThreadStatus.NeedsApproval
        run != null -> ThreadStatus.Running
        meta.unread -> ThreadStatus.NewReply
        meta.runState == RunState.Failed -> ThreadStatus.Failed
        meta.runState == RunState.Stopped -> ThreadStatus.Stopped
        meta.runState == RunState.Interrupted -> ThreadStatus.Interrupted
        else -> null
    }

    /** Pushes run bookkeeping to the screens: the list's markers, and whether the open chat is running or waiting. */
    private fun publish() {
        val threads = deps.threads.list()
        val open = activeThread?.let { runs[it] }
        _state.update {
            it.copy(
                threads = threads,
                threadStatus = threads.mapNotNull { m -> statusOf(m, runs[m.id])?.let { st -> m.id to st } }.toMap(),
                running = open != null,
                pendingApproval = open?.pending,
            )
        }
    }

    override fun closeChat() {
        activeThread = null // the run, if any, carries on
        _state.update { it.copy(screen = Screen.Threads, chat = null) }
        publish()
    }

    override fun deleteThread(id: String) {
        runs[id]?.job?.cancel()
        if (activeThread == id) closeChat()
        deps.threads.delete(id)
        publish()
    }

    override fun renameThread(id: String, title: String) {
        // One line, trimmed, and not absurdly long. A blank name is ignored rather than erasing the title.
        val clean = title.lines().joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)
        if (clean.isEmpty() || deps.threads.meta(id) == null) return
        deps.threads.setTitle(id, clean)
        log("thread", "renamed thread $id")
        _state.update { st ->
            st.copy(
                threads = deps.threads.list(),
                chat = st.chat?.let { if (it.threadId == id) it.copy(title = clean) else it },
            )
        }
    }

    override fun clearNotes() {
        val id = activeThread ?: return
        deps.threads.memory(id).write("")
        updateChat { it.copy(notes = "") }
    }

    // --- settings ---

    override fun openSettings() = _state.update { it.copy(screen = Screen.Settings, settingsMessage = null) }

    override fun closeSettings() = _state.update { it.copy(screen = Screen.Threads, settingsMessage = null) }

    override fun saveSettings(settings: AppSettings, apiKey: String) {
        val clean = settings.coerced()
        val key = apiKey.trim()
        val problem = clean.validationError() ?: Backend(clean.baseUrl).validate(key)
        if (problem != null) {
            _state.update { it.copy(settingsMessage = problem) }
            return
        }
        deps.settings.save(clean)
        deps.secrets.put(Backend(clean.baseUrl).secretName, key)
        _state.update { it.copy(settings = clean, apiKey = key, screen = Screen.Threads, settingsMessage = null, error = null) }
    }

    override fun setAlwaysAllow(on: Boolean) {
        val updated = _state.value.settings.copy(alwaysAllow = on)
        deps.settings.save(updated)
        _state.update { it.copy(settings = updated) }
        if (on) runs.values.forEach { it.approval?.complete(Decision.Allow) } // approvals already waiting, in any thread
    }

    override fun testConnection(settings: AppSettings, apiKey: String) {
        val clean = settings.coerced()
        val key = apiKey.trim()
        val problem = clean.validationError() ?: Backend(clean.baseUrl).validate(key)
        if (problem != null) {
            _state.update { it.copy(settingsMessage = problem) }
            return
        }
        _state.update { it.copy(settingsMessage = "Connecting…") }
        loadModels(clean, key) { msg -> _state.update { it.copy(settingsMessage = msg) } }
    }

    private fun loadModels(settings: AppSettings, apiKey: String, onError: (String) -> Unit) {
        _state.update { it.copy(loadingModels = true) }
        viewModelScope.launch {
            try {
                val models = deps.listModels(settings, apiKey.ifBlank { null }).sortedBy { it.name }
                _state.update {
                    it.copy(
                        models = models, loadingModels = false,
                        settingsMessage = if (it.screen == Screen.Settings) "Connected: ${models.size} models available" else it.settingsMessage,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loadingModels = false) }
                onError(e.message ?: "Could not connect")
            }
        }
    }

    // --- remote machines ---

    override fun openRemoteSetup() = _state.update { it.copy(screen = Screen.RemoteSetup, setup = SetupState()) }

    override fun closeRemoteSetup() {
        cancelSetup()
        _state.update { it.copy(screen = Screen.Settings, setup = SetupState(), settingsMessage = null) }
    }

    override fun startRemoteSetup(form: SetupForm) {
        if (_state.value.setup.running) return
        _state.update { it.copy(setup = SetupState(running = true, log = listOf("Connecting to ${form.host}"))) }
        setupJob = viewModelScope.launch(ioDispatcher) {
            try {
                val result = deps.sshConnect(SshTarget(form.host, form.sshPort, form.user), form.auth, HostKeyCheck { host, key -> askHostKey(host, key) }).use { shell ->
                    setupShell = shell
                    RunnerBootstrapper(deps.runnerDist(), RunnerInstall(port = form.httpsPort)).run(shell, form.host) { line -> logSetup(line) }
                }
                setupShell = null // the SSH session is finished and nothing from it is kept
                val env = RemoteEnvironment(UUID.randomUUID().toString(), form.name.ifBlank { form.host }, result.url, result.certSha256)
                deps.secrets.put(env.tokenSecretName, result.token)
                deps.environments.save(env)
                logSetup("Checking that this phone can reach it")
                val reachable = runCatching { deps.remoteToolbox(env, result.token, "setup-check").check() }
                _state.update {
                    it.copy(
                        environments = deps.environments.list(),
                        setup = it.setup.copy(
                            running = false, finished = true,
                            warning = reachable.exceptionOrNull()?.let { e ->
                                "The machine is set up, but this phone cannot reach ${env.url} yet: ${(e.message ?: "unknown error").removePrefix("error: ")} " +
                                    "If the machine has a firewall or cloud security group, allow TCP port ${form.httpsPort}, then use Test."
                            },
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is SshException, is BootstrapException, is IllegalArgumentException -> e.message
                    else -> "Setup failed: ${e.message ?: e::class.simpleName}"
                }
                _state.update { it.copy(setup = it.setup.copy(running = false, error = message ?: "Setup failed")) }
            } finally {
                hostKeyAnswer = null
                setupShell = null
                _state.update { it.copy(setup = it.setup.copy(running = false, hostKeyPrompt = null)) }
            }
        }
    }

    override fun answerHostKey(trust: Boolean) {
        hostKeyAnswer?.complete(trust)
    }

    private fun cancelSetup() {
        hostKeyAnswer?.complete(false)
        runCatching { setupShell?.close() }
        setupJob?.cancel()
        setupJob = null
    }

    /** Called on the SSH thread; blocks until the person has compared the fingerprint and answered. */
    private fun askHostKey(host: String, key: HostKey): Boolean {
        val answer = CompletableDeferred<Boolean>()
        hostKeyAnswer = answer
        _state.update { it.copy(setup = it.setup.copy(hostKeyPrompt = HostKeyPrompt(host, key.algorithm, key.sha256))) }
        return try {
            runBlocking { answer.await() }
        } finally {
            _state.update { it.copy(setup = it.setup.copy(hostKeyPrompt = null)) }
        }
    }

    private fun logSetup(line: String) = _state.update { it.copy(setup = it.setup.copy(log = it.setup.log + line)) }

    override fun testEnvironment(id: String) {
        val env = deps.environments.list().firstOrNull { it.id == id } ?: return
        val token = deps.secrets.get(env.tokenSecretName)
        if (token == null) {
            _state.update { it.copy(environmentMessage = "${env.name}: the access token is missing. Set the machine up again.") }
            return
        }
        _state.update { it.copy(environmentMessage = "${env.name}: connecting…") }
        viewModelScope.launch {
            val message = try {
                val tools = withContext(ioDispatcher) { deps.remoteToolbox(env, token, "setup-check").check() }
                "${env.name}: connected, $tools tools available"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "${env.name}: ${(e.message ?: "could not connect").removePrefix("error: ")}"
            }
            _state.update { it.copy(environmentMessage = message) }
        }
    }

    override fun removeEnvironment(id: String) {
        val env = deps.environments.list().firstOrNull { it.id == id } ?: return
        deps.environments.remove(id)
        deps.secrets.put(env.tokenSecretName, null)
        _state.update {
            it.copy(
                environments = deps.environments.list(),
                environmentMessage = if (env.isDigitalOcean) {
                    "${env.name} was removed from this app, but the machine still exists at DigitalOcean and is still billed. Delete droplet ${env.providerId} in the DigitalOcean dashboard to stop that."
                } else {
                    "${env.name} was removed from this app. Its files stay on the machine."
                },
            )
        }
    }

    // --- DigitalOcean ---

    override fun dismissCrash() {
        deps.clearCrashReport()
        _state.update { it.copy(crash = null) }
    }

    override fun dismissDigitalOceanFailure() {
        log("do", "went back to the options")
        _state.update { it.copy(digitalOcean = it.digitalOcean.copy(failed = false, error = null, warning = null, log = emptyList())) }
    }

    override fun clearLog() { deps.log?.clear() }

    /** The log with a header about the build and device, written next to the log so it can be shared as a file. */
    fun exportLogFile(header: String): File? {
        val log = deps.log ?: return null
        return File(log.file.parentFile, "share.log").also { it.writeText(log.exportText(header)) }
    }

    fun logText(header: String): String = deps.log?.exportText(header).orEmpty()

    override fun openDigitalOcean() {
        log("do", "opened the DigitalOcean screen")
        val saved = deps.secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET)
        _state.update { it.copy(screen = Screen.DigitalOceanSetup, digitalOcean = DigitalOceanState(hasSavedToken = saved != null)) }
        if (saved != null) loadDigitalOcean(saved, save = false)
    }

    override fun closeDigitalOcean() {
        cancelDigitalOceanSetup()
        _state.update { it.copy(screen = Screen.Settings, digitalOcean = DigitalOceanState(hasSavedToken = deps.secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET) != null), settingsMessage = null) }
    }

    override fun connectDigitalOcean(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) {
            _state.update { it.copy(digitalOcean = it.digitalOcean.copy(error = "Paste your DigitalOcean API token.")) }
            return
        }
        loadDigitalOcean(clean, save = true)
    }

    override fun forgetDigitalOceanToken() {
        deps.secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, null)
        _state.update { it.copy(digitalOcean = DigitalOceanState()) }
    }

    private fun loadDigitalOcean(token: String, save: Boolean) {
        log("do", "loading regions and sizes (saved token: ${!save})")
        _state.update { it.copy(digitalOcean = it.digitalOcean.copy(loading = true, error = null)) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val api = deps.digitalOcean(token)
                val regions = api.regions().filter { it.available }.sortedBy { it.name }
                val sizes = api.sizes()
                val missing = api.missingPermissions()
                log("do", "loaded ${regions.size} regions and ${sizes.size} sizes; missing permissions: ${missing.ifEmpty { listOf("none") }.joinToString()}")
                if (missing.isNotEmpty()) {
                    _state.update {
                        it.copy(digitalOcean = it.digitalOcean.copy(
                            loading = false, connected = false,
                            error = "This token cannot create machines yet. It is missing: ${missing.joinToString(", ")}. " +
                                "In DigitalOcean (API, then your token) add those permissions, or make a new token with all of: droplet create, read and delete, " +
                                "and read for regions, sizes, actions, images, snapshots and VPCs.",
                        ))
                    }
                    return@launch
                }
                if (save) deps.secrets.put(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET, token)
                _state.update { it.copy(digitalOcean = it.digitalOcean.copy(loading = false, connected = true, hasSavedToken = true, regions = regions, sizes = sizes)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logError("do", "loading regions and sizes failed", e)
                _state.update { it.copy(digitalOcean = it.digitalOcean.copy(loading = false, connected = false, error = describe(e, "Could not reach DigitalOcean."))) }
            }
        }
    }

    override fun createDigitalOceanMachine(name: String, region: String, size: String) {
        log("do", "create pressed: name=\"$name\" region=$region size=$size (already creating: ${_state.value.digitalOcean.creating})")
        if (_state.value.digitalOcean.creating) return
        val token = deps.secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET)
        if (token == null) {
            log("do", "no usable saved token")
            return failToStart("The saved DigitalOcean token could not be read. Tap \"Forget the saved token\" and paste it again.")
        }
        val chosen = _state.value.digitalOcean.sizes.firstOrNull { it.slug == size }
            ?: return failToStart("That size is not available any more. Choose another.")
        val machineName = name.trim().ifEmpty { "kamal" }
        _state.update { it.copy(digitalOcean = it.digitalOcean.copy(creating = true, failed = false, error = null, warning = null, log = listOf("Starting"), finished = false)) }
        doJob = viewModelScope.launch(ioDispatcher) {
            try {
                val dist = deps.runnerDist()
                log("do", "runner program loaded (${dist.size} bytes)")
                val setup = deps.dropletSetup(deps.digitalOcean(token), dist) { id ->
                    deps.orphans.add(id)
                    log("do", "droplet $id could not be deleted; remembered so it can be retried")
                    _state.update { it.copy(orphanDroplets = deps.orphans.list()) }
                }
                val result = setup.create(DropletSpec(dropletName(machineName), region, size)) { line ->
                    log("do", line)
                    _state.update { it.copy(digitalOcean = it.digitalOcean.copy(log = it.digitalOcean.log + line)) }
                }
                val env = RemoteEnvironment(
                    id = UUID.randomUUID().toString(), name = machineName, url = result.runner.url, certSha256 = result.runner.certSha256,
                    provider = RemoteEnvironment.DIGITALOCEAN, providerId = result.dropletId.toString(), monthlyUsd = chosen.monthlyUsd,
                )
                deps.secrets.put(env.tokenSecretName, result.runner.token)
                deps.environments.save(env)
                log("do", "machine saved: ${env.name} at ${env.url} (droplet ${env.providerId})")
                _state.update { it.copy(digitalOcean = it.digitalOcean.copy(log = it.digitalOcean.log + "Checking that this phone can reach it")) }
                val reachable = runCatching { deps.remoteToolbox(env, result.runner.token, "setup-check").check() }
                _state.update {
                    it.copy(
                        environments = deps.environments.list(),
                        digitalOcean = it.digitalOcean.copy(
                            creating = false, finished = true,
                            warning = reachable.exceptionOrNull()?.let { e ->
                                "The machine is running, but this phone cannot reach it yet: ${(e.message ?: "unknown error").removePrefix("error: ")} Use Test in Settings to try again."
                            },
                        ),
                    )
                }
            } catch (e: CancellationException) {
                log("do", "creation cancelled")
                _state.update { it.copy(digitalOcean = it.digitalOcean.copy(creating = false, failed = true, error = "Cancelled. The log shows what happened to the machine.")) }
                throw e
            } catch (e: Throwable) {
                logError("do", "creating the machine failed", e)
                // Not just Exception: an Error here would otherwise kill the app and look like a glitch with nothing to report.
                _state.update { it.copy(digitalOcean = it.digitalOcean.copy(creating = false, failed = true, error = describe(e, "Setup failed."))) }
            }
        }
    }

    override fun deleteOrphan(id: Long) {
        val token = deps.secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET)
        if (token == null) {
            _state.update { it.copy(environmentMessage = "Add your DigitalOcean token (Create a DigitalOcean machine, then Connect) to delete droplet $id, or delete it in the DigitalOcean dashboard.") }
            return
        }
        log("do", "deleting leftover droplet $id")
        viewModelScope.launch(ioDispatcher) {
            try {
                deps.digitalOcean(token).deleteDroplet(id)
                deps.orphans.remove(id)
                log("do", "leftover droplet $id deleted")
                _state.update { it.copy(orphanDroplets = deps.orphans.list(), environmentMessage = "Droplet $id was deleted. It will not be billed any more.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("do", "deleting leftover droplet $id failed", e)
                _state.update { it.copy(environmentMessage = "Droplet $id was not deleted: ${e.message}. Try again, or delete it in the DigitalOcean dashboard.") }
            }
        }
    }

    private fun failToStart(message: String) =
        _state.update { it.copy(digitalOcean = it.digitalOcean.copy(error = message)) }

    /** A message a person can act on, including the kind of error when it has no message of its own. */
    private fun describe(e: Throwable, fallback: String): String =
        e.message?.takeIf { it.isNotBlank() } ?: "$fallback (${e::class.java.simpleName})"

    override fun cancelDigitalOceanSetup() {
        doJob?.cancel() // the setup deletes the machine it already created
        doJob = null
    }

    override fun deleteMachine(id: String) {
        val env = deps.environments.list().firstOrNull { it.id == id } ?: return
        if (!env.isDigitalOcean) return removeEnvironment(id)
        val token = deps.secrets.get(RemoteEnvironment.DIGITALOCEAN_TOKEN_SECRET)
        if (token == null) {
            _state.update { it.copy(environmentMessage = "${env.name}: add your DigitalOcean token (Create a DigitalOcean machine, then Connect) so the machine can be deleted, or delete droplet ${env.providerId} in the DigitalOcean dashboard.") }
            return
        }
        _state.update { it.copy(environmentMessage = "${env.name}: deleting at DigitalOcean…") }
        viewModelScope.launch(ioDispatcher) {
            try {
                deps.digitalOcean(token).deleteDroplet(env.providerId!!.toLong())
                deps.environments.remove(env.id)
                deps.secrets.put(env.tokenSecretName, null)
                _state.update { it.copy(environments = deps.environments.list(), environmentMessage = "${env.name} was deleted at DigitalOcean. It will not be billed any more.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep it listed: the machine may still exist and be billing.
                _state.update { it.copy(environmentMessage = "${env.name} was not deleted: ${e.message}. It may still be billing; delete droplet ${env.providerId} in the DigitalOcean dashboard.") }
            }
        }
    }

    /** DigitalOcean droplet names allow letters, digits, dots and dashes. */
    private fun dropletName(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9.-]+"), "-").trim('-', '.').ifEmpty { "kamal" }.take(60)

    // --- chatting ---

    override fun send(text: String) {
        val s = _state.value
        val chat = s.chat ?: return
        val id = chat.threadId
        if (text.isBlank() || runs.containsKey(id)) return
        val settings = s.settings
        val firstMessage = history.none { it.role == "user" }
        val user = Message.user(text.trim())
        persist(id, user)
        // Only the first message names a thread, and only if it still has the placeholder name.
        if (firstMessage && chat.title == DEFAULT_TITLE) {
            val title = titleFrom(text)
            deps.threads.setTitle(id, title)
            updateChat { it.copy(title = title) }
        }
        _state.update { it.copy(error = null) }
        updateChat { it.copy(items = it.items + ChatItem.User(ids.incrementAndGet(), text.trim())) }
        val run = ThreadRun().also { it.items = _state.value.chat!!.items }
        runs[id] = run
        deps.threads.setRun(id, RunState.Running)
        publish()

        val memory = deps.threads.memory(id)
        val remote = chat.workspace != DEVICE_WORKSPACE
        run.job = viewModelScope.launch(runDispatcher) {
            var cancelled = false
            try {
                val workTools = try {
                    workTools(chat, id)
                } catch (e: ToolException) {
                    val msg = e.message?.removePrefix("error: ")?.replaceFirstChar { c -> c.uppercase() }
                    run.failure = msg
                    if (activeThread == id) _state.update { it.copy(error = msg) }
                    return@launch
                }
                val loop = AgentLoop(
                    model = deps.modelFactory(settings, chat.model, s.apiKey.ifBlank { null }),
                    tools = ToolRegistry(workTools + memoryTools(memory)),
                    permissions = PermissionPolicy(Approver { tool, args -> if (_state.value.settings.alwaysAllow) Decision.Allow else askUser(id, tool, args) }),
                    config = AgentConfig(
                        systemPrompt = DefaultPrompt.build("workspace", memory.read(), remote),
                        systemPromptProvider = { DefaultPrompt.build("workspace", memory.read(), remote) },
                        contextCharBudget = settings.contextCharBudget(),
                    ),
                )
                loop.run(history) { onEvent(id, it) }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                runs.remove(id)
                val seen = activeThread == id // looking at it now, so a finished reply is not "new"
                val result = when {
                    cancelled -> RunState.Stopped
                    run.failure != null -> RunState.Failed
                    else -> RunState.Idle
                }
                // How it ended is kept even if they watched it end, so the list still says so after they leave.
                deps.threads.setRun(id, result, error = if (result == RunState.Failed) run.failure else null, unread = !seen && result == RunState.Idle)
                publish()
            }
        }
    }

    /** The phone's own sandbox, or the files and shell of the machine this thread lives on. */
    private suspend fun workTools(chat: ChatState, threadId: String): List<Tool> {
        if (chat.workspace == DEVICE_WORKSPACE) return fileTools(Workspace(deps.threads.workspace(threadId)))
        val env = deps.environments.list().firstOrNull { "$REMOTE_PREFIX${it.id}" == chat.workspace }
            ?: throw ToolException("error: this thread's machine was removed. Start a new thread to use another one.")
        val token = deps.secrets.get(env.tokenSecretName)
            ?: throw ToolException("error: the access token for ${env.name} is missing. Set the machine up again.")
        return try {
            deps.remoteToolbox(env, token, threadId).tools()
        } catch (e: ToolException) {
            throw ToolException("error: ${env.name}: ${e.message?.removePrefix("error: ")}")
        }
    }

    private fun workspaceLabel(workspace: String): String =
        if (workspace == DEVICE_WORKSPACE) "This phone"
        else deps.environments.list().firstOrNull { "$REMOTE_PREFIX${it.id}" == workspace }?.name ?: "Removed machine"

    /** Stops the open thread's run. Runs in other threads are not touched. */
    override fun stop() {
        activeThread?.let { runs[it]?.job?.cancel() }
    }

    override fun respond(allow: Boolean) {
        activeThread?.let { runs[it] }?.approval?.complete(if (allow) Decision.Allow else Decision.Deny())
    }

    private suspend fun askUser(threadId: String, tool: Tool, args: Args): Decision {
        val run = runs[threadId] ?: return Decision.Deny("the run was stopped")
        val deferred = CompletableDeferred<Decision>()
        run.approval = deferred
        run.pending = PendingApproval(tool.name, describe(tool.name, args.toMap()))
        publish()
        try {
            return deferred.await()
        } finally {
            run.approval = null
            run.pending = null
            publish()
        }
    }

    private fun persist(threadId: String, message: Message) {
        // The transcript in memory is the open thread's; a run in another thread only goes to its own file.
        if (threadId == activeThread) history = history + message
        deps.threads.append(threadId, message)
    }

    private fun updateChat(f: (ChatState) -> ChatState) = _state.update { st -> st.copy(chat = st.chat?.let(f)) }

    private fun onEvent(threadId: String, e: AgentEvent) {
        val run = runs[threadId] ?: ThreadRun() // already removed (deleted thread): events still must not touch another chat
        /** Changes the thread's live items, and the open chat too if this is the thread being looked at. */
        fun items(f: (List<ChatItem>) -> List<ChatItem>) {
            run.items = f(run.items)
            if (threadId == activeThread) updateChat { it.copy(items = run.items) }
        }
        when (e) {
            is AgentEvent.TextDelta -> items { list ->
                val last = list.lastOrNull()
                if (last is ChatItem.Assistant && run.streaming) {
                    list.dropLast(1) + last.copy(text = last.text + e.text)
                } else {
                    run.streaming = true
                    list + ChatItem.Assistant(ids.incrementAndGet(), e.text)
                }
            }
            is AgentEvent.MessageAdded -> {
                persist(threadId, e.message)
                if (e.message.role == "assistant") finalizeAssistant(run, ::items, e.message.content)
            }
            is AgentEvent.ToolStarted -> items {
                it + ChatItem.ToolCall(ids.incrementAndGet(), e.name, summarizeArgs(e.args), ToolStatus.Running)
            }
            is AgentEvent.ToolFinished -> {
                items { list ->
                    val status = toolStatusFor(e.result.output)
                    val idx = list.indexOfLast { it is ChatItem.ToolCall && it.name == e.name && it.status == ToolStatus.Running }
                    if (idx >= 0) {
                        list.toMutableList().also { l -> l[idx] = (list[idx] as ChatItem.ToolCall).copy(status = status, output = e.result.output) }
                    } else {
                        // Rejected before it started (unknown tool, bad arguments): still show it.
                        list + ChatItem.ToolCall(ids.incrementAndGet(), e.name, "", status, e.result.output)
                    }
                }
                if ((e.name == "remember" || e.name == "forget") && threadId == activeThread) {
                    val notes = deps.threads.memory(threadId).read()
                    updateChat { it.copy(notes = notes) }
                }
            }
            is AgentEvent.Usage -> Unit
            is AgentEvent.Finished -> {
                val msg = when (e.reason) {
                    FinishReason.COMPLETED -> null
                    FinishReason.LOOP -> "Stopped: the model kept repeating the same call."
                    FinishReason.EMPTY_REPLY -> "The model returned an empty reply."
                    FinishReason.MODEL_ERROR -> e.error ?: "Request failed"
                }
                run.failure = msg
                if (msg != null && threadId == activeThread) _state.update { it.copy(error = msg) }
            }
        }
    }

    /** The streamed bubble becomes the final message; replies that arrived without deltas are added whole. */
    private fun finalizeAssistant(run: ThreadRun, items: ((List<ChatItem>) -> List<ChatItem>) -> Unit, content: String) {
        items { list ->
            val last = list.lastOrNull()
            when {
                run.streaming && last is ChatItem.Assistant ->
                    list.dropLast(1) + (if (content.isBlank()) emptyList() else listOf(last.copy(text = content)))
                content.isNotBlank() -> list + ChatItem.Assistant(ids.incrementAndGet(), content)
                else -> list
            }
        }
        run.streaming = false
    }

    private fun describe(tool: String, args: Map<String, Any>): String = when (tool) {
        "edit_file" -> "${args["path"]}\n" + (args["old_string"] as String).lines().joinToString("\n") { "- $it" } +
            "\n" + (args["new_string"] as String).lines().joinToString("\n") { "+ $it" }
        "write_file" -> "${args["path"]}\n" + (args["content"] as String)
        "run_command" -> "$ ${args["command"]}" + (args["timeout_seconds"]?.let { "\n(stops after $it s)" } ?: "")
        else -> args.entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }.take(600)

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(AppDeps.production(context.applicationContext)) }
        }
    }
}
