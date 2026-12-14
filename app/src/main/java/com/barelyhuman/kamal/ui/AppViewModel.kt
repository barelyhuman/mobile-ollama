package com.barelyhuman.kamal.ui

import android.app.ActivityManager
import android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.barelyhuman.kamal.KamalApp
import com.barelyhuman.kamal.assistant.AgentConfig
import com.barelyhuman.kamal.assistant.AgentEvent
import com.barelyhuman.kamal.assistant.AgentLoop
import com.barelyhuman.kamal.assistant.AppSettings
import com.barelyhuman.kamal.assistant.Approver
import com.barelyhuman.kamal.assistant.CONTINUE_PROMPT
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.THINKING_LIMIT_MESSAGE
import com.barelyhuman.kamal.models.Recommended
import com.barelyhuman.kamal.assistant.DefaultPrompt
import com.barelyhuman.kamal.assistant.FinishReason
import com.barelyhuman.kamal.assistant.Memory
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.PermissionPolicy
import com.barelyhuman.kamal.assistant.Tool
import com.barelyhuman.kamal.assistant.ToolRegistry
import com.barelyhuman.kamal.assistant.HttpWebClient
import com.barelyhuman.kamal.assistant.ToolStatus
import com.barelyhuman.kamal.assistant.webTools
import com.barelyhuman.kamal.assistant.memoryTools
import com.barelyhuman.kamal.assistant.rebuildItems
import com.barelyhuman.kamal.assistant.summarizeArgs
import com.barelyhuman.kamal.assistant.thread.FileThreadStore
import com.barelyhuman.kamal.assistant.thread.RunState
import com.barelyhuman.kamal.assistant.thread.ThreadMeta
import com.barelyhuman.kamal.assistant.titleFrom
import com.barelyhuman.kamal.assistant.toolStatusFor
import com.barelyhuman.kamal.data.AppLog
import com.barelyhuman.kamal.data.CpuInfo
import com.barelyhuman.kamal.data.KeystoreSecretStore
import com.barelyhuman.kamal.data.GpuGuard
import com.barelyhuman.kamal.data.GpuSpeedStore
import com.barelyhuman.kamal.data.KillSwitch
import com.barelyhuman.kamal.data.LegacyMachines
import com.barelyhuman.kamal.data.PrefsSettingsStore
import com.barelyhuman.kamal.data.SecretStore
import com.barelyhuman.kamal.data.SettingsStore
import com.barelyhuman.kamal.engine.JniApi
import com.barelyhuman.kamal.engine.LlamaEngine
import com.barelyhuman.kamal.engine.LlamaModelClient
import com.barelyhuman.kamal.models.DownloadProgress
import com.barelyhuman.kamal.models.Downloader
import com.barelyhuman.kamal.models.HfFile
import com.barelyhuman.kamal.models.HuggingFaceClient
import com.barelyhuman.kamal.models.ModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A model loaded into memory, kept between replies (see EngineHolder). Closing it frees the memory. */
interface LoadedModel : ModelClient, AutoCloseable {
    /** The client for one reply. Temperature is per reply and never needs a reload; the default ignores it. */
    fun client(temperature: Float): ModelClient = this

    /** What the engine said about where the model went (devices found, layers on the GPU). For the log. */
    val backend: String get() = ""

    /** How many layers the load put on the GPU; 0 when it runs on the CPU, -1 when it does not say. */
    val gpuLayers: Int get() = -1

    /** True for hybrid models (Mamba/SSM layers), which the engine keeps on the CPU even when the GPU is on. */
    val recurrent: Boolean get() = false
}

/** Everything the ViewModel needs from outside, so tests can run it on the JVM with a scripted model. */
class AppDeps(
    val threads: FileThreadStore,
    val settings: SettingsStore,
    val secrets: SecretStore,
    val store: ModelStore,
    val hub: (token: String?) -> HuggingFaceClient = { token -> HuggingFaceClient(token = { token }) },
    val downloader: (HuggingFaceClient) -> Downloader = { Downloader(it) },
    /** Loads a model file into memory. Slow (seconds) and blocking. */
    val loadModel: (file: File, settings: AppSettings, gpu: Boolean) -> LoadedModel,
    /** Remembers that the GPU is in use, so a crash or kill while it was can be noticed on the next start. */
    val gpuGuard: GpuGuard = GpuGuard(File.createTempFile("gpu", ".guard").also { it.delete() }),
    /** How fast each model wrote on the CPU against the GPU, so the app can turn the GPU off when it is slower. */
    val gpuSpeed: GpuSpeedStore = GpuSpeedStore(File.createTempFile("gpu-speed", ".txt").also { it.delete() }),
    /** The tools offered to the model for one thread. */
    val tools: (memory: Memory) -> List<Tool> = { memoryTools(it) },
    val totalRamBytes: () -> Long = { 0 },
    /** The phone's fast cores, so Settings can say what automatic threads means here. */
    val cpuInfo: () -> CpuInfo = { CpuInfo.read() },
    /** Why the app crashed last time, if it did. */
    val crashReport: () -> String? = { null },
    val clearCrashReport: () -> Unit = {},
    val log: AppLog? = null,
    /** The model engine's own warnings and errors (native code), for the shared log. */
    val engineLog: () -> String = { "" },
    /** Empties the model engine's log file too, so old lines (and the loader's dots) do not come back in the next export. */
    val clearEngineLog: () -> Unit = {},
    /** Lines about cloud machines the old version created (see LegacyMachines), empty once dismissed. */
    val legacyMachines: () -> List<String> = { emptyList() },
    val dismissLegacyMachines: () -> Unit = {},
    /** Registers a listener for the system running short of memory (level as in ComponentCallbacks2); returns how to unregister. */
    val onTrimMemory: ((level: Int) -> Unit) -> (() -> Unit) = { { } },
) {
    companion object {
        fun production(context: Context): AppDeps {
            val app = context.applicationContext as android.app.Application
            val crashes = KamalApp.crashReporter(app)
            val secrets = KeystoreSecretStore(context)
            val log = AppLog(File(context.filesDir, "logs/app.log"), knownSecrets = { listOfNotNull(secrets.get(HF_TOKEN_SECRET)) })
            return AppDeps(
                threads = FileThreadStore(File(context.filesDir, "threads")),
                settings = PrefsSettingsStore(context),
                secrets = secrets,
                store = ModelStore(File(context.filesDir, "models")),
                gpuGuard = GpuGuard(File(context.filesDir, "gpu-in-use")),
                gpuSpeed = GpuSpeedStore(File(context.filesDir, "gpu-speed.txt")),
                loadModel = { file, s, gpu ->
                    // First use loads the native libraries (and tells them where the per-CPU and GPU backends are installed,
                    // and where the GPU driver may keep its compiled kernels so they are not rebuilt on every load).
                    JniApi.init(context.applicationInfo.nativeLibraryDir, File(context.cacheDir, "gpu-kernels").also { it.mkdirs() }.path)
                    // Engine warnings and errors (and a native abort's message) go here, written so they survive a crash.
                    JniApi.setLogFile(engineLogFile(context).path)
                    val engine = LlamaEngine(JniApi, file.path, s.numCtx, s.threads, gpu)
                    val client = LlamaModelClient(engine, temperature = s.temperature.toFloat())
                    object : LoadedModel, ModelClient by client {
                        override val backend: String get() = engine.backendLog
                        override val gpuLayers: Int get() = engine.gpuLayers
                        override val recurrent: Boolean get() = engine.recurrent
                        override fun client(temperature: Float): ModelClient = LlamaModelClient(engine, temperature = temperature)
                        override fun close() = engine.close()
                    }
                },
                tools = { memory -> memoryTools(memory) + webTools(HttpWebClient()) },
                totalRamBytes = {
                    val info = ActivityManager.MemoryInfo()
                    (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
                    info.totalMem
                },
                crashReport = crashes::pending,
                clearCrashReport = crashes::clear,
                log = log,
                engineLog = { engineLogFile(context).takeIf { it.isFile }?.readText()?.takeLast(20_000).orEmpty() },
                clearEngineLog = { engineLogFile(context).takeIf { it.isFile }?.writeText("") },
                legacyMachines = { LegacyMachines.read(context) },
                dismissLegacyMachines = { LegacyMachines.dismiss(context) },
                onTrimMemory = { listener ->
                    val callbacks = object : android.content.ComponentCallbacks2 {
                        override fun onTrimMemory(level: Int) = listener(level)
                        override fun onLowMemory() = listener(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
                    }
                    app.registerComponentCallbacks(callbacks)
                    ({ app.unregisterComponentCallbacks(callbacks) })
                },
            )
        }
    }
}

const val HF_TOKEN_SECRET = "hf-token"
const val MAX_TITLE = 80
private const val PUBLISH_EVERY_MS = 50L
private const val DEFAULT_TITLE = "New thread"
/** Most tokens one model call may write; a longer reply is cut off and offers Continue. */
private const val MAX_REPLY_TOKENS = 1024
/** Fewest tokens a speed measurement needs: a three-token reply is all load time and noise. */
private const val SPEED_SAMPLE_TOKENS = 8
/** How much slower than the CPU the GPU must be before it is turned off, so one unlucky reply does not decide it. */
private const val GPU_SLOWER = 0.9

class AppViewModel(
    private val deps: AppDeps,
    private val runDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Milliseconds, monotonic. Injected so tests can drive the streaming throttle and the writing speed. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    idleUnloadMs: Long = EngineHolder.IDLE_UNLOAD_MS,
) : ViewModel(), AppActions {
    private val ids = AtomicLong()
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** One record per thread with a reply being written. A reply goes on when the person leaves the chat. */
    private class ThreadRun {
        var job: Job? = null
        /** True while the last item is an assistant message still receiving text. */
        @Volatile var streaming = false
        /** The thread's live chat items; the open chat mirrors them, and reopening the thread starts from them. */
        @Volatile var items: List<ChatItem> = emptyList()
        @Volatile var failure: String? = null
        @Volatile var phase: RunPhase? = null
        /** Text pieces of the current model call and when the first came, for the live speed. */
        var pieces = 0
        var firstPieceMs = 0L
        /** When the first reasoning piece of the current model call came; null before it, and after the answer starts. */
        var reasoningStartMs: Long? = null
        /** The reply ended at the reply limit with text; the chat offers Continue. */
        @Volatile var truncated = false
    }
    private val runs = ConcurrentHashMap<String, ThreadRun>()
    private val downloadJobs = ConcurrentHashMap<String, Job>()

    /** Transcript of the open thread, sent back to the model each turn (the loop adds the system prompt). */
    @Volatile private var history = listOf<Message>()
    @Volatile private var activeThread: String? = null

    private fun log(tag: String, message: String) { deps.log?.add(tag, message) }

    /** The loaded model, kept between replies. */
    private val engine = EngineHolder(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        guard = deps.gpuGuard,
        loader = deps.loadModel,
        log = ::log,
        logError = { tag, msg, e -> deps.log?.error(tag, msg, e) },
        idleMs = idleUnloadMs,
    )
    private val stopTrimListener = deps.onTrimMemory { level ->
        // TRIM_MEMORY_BACKGROUND (40) is what Android sends when the app is merely put in the background: keeping the
        // model then means a quick return to the app costs nothing, instead of the seconds a reload takes. From
        // TRIM_MEMORY_MODERATE (60) up the system is really short of memory and the model goes.
        if (level >= TRIM_MEMORY_MODERATE) engine.trimMemory()
    }
    private var lastPublishMs = Long.MIN_VALUE / 2
    private var trailing: Job? = null

    /** Runs when the app is being closed, just before its process is killed: record what was stopped. */
    private val stopForKill: () -> Unit = {
        val running = runs.keys.toList()
        if (running.isNotEmpty()) log("kill", "closing the app; stopping replies in ${running.size} thread(s)")
        // Written now, not by the run's own cleanup, which would not get to finish before the process ends.
        running.forEach { deps.threads.setRun(it, RunState.Stopped) }
        // Closing the app on purpose is not the GPU's fault.
        deps.gpuGuard.disarm()
        runs.values.forEach { it.job?.cancel() }
        downloadJobs.values.forEach { it.cancel() }
    }

    init { KillSwitch.register(stopForKill) }

    override fun onCleared() {
        KillSwitch.unregister(stopForKill)
        stopTrimListener()
        engine.shutdown()
    }

    private fun initialState(): UiState {
        // A reply on this phone cannot have survived the process ending.
        deps.threads.interruptRunning()
        val threads = deps.threads.list()
        var settings = deps.settings.load().coerced()
        var notice: String? = null
        if (deps.gpuGuard.wasInterrupted()) {
            // The app died while the model was on the GPU (a crash or the system running out of memory): turn it off,
            // and say why in Settings, so the switch being off is not mistaken for a choice.
            deps.gpuGuard.disarm()
            settings = settings.copy(useGpu = false, gpuTurnedOff = true).also { deps.settings.save(it) }
            notice = "The GPU stopped the app last time, so it was turned off. You can try it again in Settings."
            log("gpu", "the previous run ended while the GPU was in use; GPU turned off")
        }
        return UiState(
            error = notice,
            settings = settings,
            cpu = deps.cpuInfo(),
            hfToken = deps.secrets.get(HF_TOKEN_SECRET).orEmpty(),
            threads = threads,
            threadStatus = threads.mapNotNull { m -> statusOf(m, null)?.let { m.id to it } }.toMap(),
            installed = deps.store.list(),
            partials = deps.store.partials(),
            totalRamBytes = deps.totalRamBytes(),
            crash = deps.crashReport(),
            legacyMachines = deps.legacyMachines(),
        ).also { st ->
            log("app", "started; ${st.threads.size} thread(s), ${st.installed.size} model(s)")
            st.crash?.let { log("crash", "the previous run crashed:\n$it") }
        }
    }

    private fun statusOf(meta: ThreadMeta, run: ThreadRun?): ThreadStatus? = when {
        run != null -> ThreadStatus.Running
        meta.unread -> ThreadStatus.NewReply
        meta.runState == RunState.Failed -> ThreadStatus.Failed
        meta.runState == RunState.Stopped -> ThreadStatus.Stopped
        meta.runState == RunState.Interrupted -> ThreadStatus.Interrupted
        else -> null
    }

    private fun publish() {
        val threads = deps.threads.list()
        _state.update {
            it.copy(
                threads = threads,
                threadStatus = threads.mapNotNull { m -> statusOf(m, runs[m.id])?.let { st -> m.id to st } }.toMap(),
                running = activeThread?.let { id -> runs.containsKey(id) } == true,
            )
        }
    }

    // --- threads ---

    override fun newThread() {
        val s = _state.value
        val installed = deps.store.list()
        // Only files that can chat: helpers, vision add-ons and shards of split models cannot be loaded on their own.
        val usable = installed.filter { it.kind.isChatModel }
        val model = usable.firstOrNull { it.fileName == s.settings.defaultModel } ?: usable.firstOrNull()
        if (model == null) {
            _state.update { it.copy(screen = Screen.Models, installed = installed, error = if (installed.isEmpty()) "Download a model to start chatting." else "None of the downloaded files is a chat model. Download a full model, not a helper or add-on file.") }
            return
        }
        open(deps.threads.create(model.fileName, DEFAULT_TITLE))
    }

    override fun openThread(id: String) {
        deps.threads.meta(id)?.let(::open)
    }

    private fun open(meta: ThreadMeta) {
        activeThread = meta.id
        val run = runs[meta.id]
        val saved = deps.threads.messages(meta.id)
        history = saved
        val items = run?.items ?: rebuildItems(saved, unfinishedAreRunning = false) { ids.incrementAndGet() }
        deps.threads.markSeen(meta.id)
        val last = saved.lastOrNull()
        val cutOff = run == null && last?.role == "assistant" && last.truncated == true
        _state.update {
            it.copy(
                screen = Screen.Chat,
                chat = ChatState(
                    meta.id, meta.title, meta.model, items, deps.threads.memory(meta.id).read(), phase = run?.phase,
                    think = meta.think ?: it.settings.thinkByDefault, truncated = cutOff,
                ),
                error = run?.failure ?: meta.lastError?.takeIf { meta.runState == RunState.Failed },
                installed = deps.store.list(),
            )
        }
        publish()
    }

    override fun closeChat() {
        activeThread = null // the reply, if any, carries on
        _state.update { it.copy(screen = Screen.Threads, chat = null, error = null) }
        publish()
    }

    override fun deleteThread(id: String) {
        runs[id]?.job?.cancel()
        if (activeThread == id) closeChat()
        deps.threads.delete(id)
        publish()
    }

    override fun deleteOpenThread() {
        activeThread?.let(::deleteThread)
    }

    override fun renameThread(id: String, title: String) {
        // One line, trimmed, and not absurdly long. A blank name is ignored rather than erasing the title.
        val clean = title.lines().joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)
        if (clean.isEmpty() || deps.threads.meta(id) == null) return
        deps.threads.setTitle(id, clean)
        _state.update { st -> st.copy(threads = deps.threads.list(), chat = st.chat?.let { if (it.threadId == id) it.copy(title = clean) else it }) }
    }

    // --- chat ---

    override fun send(text: String) = sendMessage(text, visible = true)

    override fun continueReply() = sendMessage(CONTINUE_PROMPT, visible = false)

    override fun setThink(on: Boolean) {
        val id = activeThread ?: return
        deps.threads.setThink(id, on)
        updateChat { if (it.threadId == id) it.copy(think = on) else it }
    }

    /** [visible] false is the harness's own prompt (Continue): it is saved and sent, but never shown as something the person said. */
    private fun sendMessage(text: String, visible: Boolean) {
        val s = _state.value
        val chat = s.chat ?: return
        val id = chat.threadId
        if (text.isBlank() || runs.containsKey(id)) return
        val firstMessage = history.none { it.role == "user" }
        persist(id, Message.user(text.trim()))
        // Only the first message names a thread, and only if it still has the placeholder name.
        if (visible && firstMessage && chat.title == DEFAULT_TITLE) {
            val title = titleFrom(text)
            deps.threads.setTitle(id, title)
            updateChat { it.copy(title = title) }
        }
        _state.update { it.copy(error = null) }
        updateChat {
            it.copy(
                items = if (visible) it.items + ChatItem.User(ids.incrementAndGet(), text.trim()) else it.items,
                speed = null, truncated = false,
            )
        }
        val run = ThreadRun().also { it.items = _state.value.chat!!.items }
        runs[id] = run
        deps.threads.setRun(id, RunState.Running)
        publish()

        val settings = s.settings
        val think = deps.threads.meta(id)?.think ?: settings.thinkByDefault
        val memory = deps.threads.memory(id)
        val transcript = history // this thread's; the open thread can change while the reply waits for the model
        launchRun(id, run) {
            val file = deps.store.file(chat.model)
            if (file == null) {
                fail(id, run, "This thread's model is not on the phone. Pick another one with the model name above the message box.")
                return@launchRun
            }
            try {
                engine.withModel(file, settings, onLoading = { setPhase(id, run, RunPhase.Loading) }) { model ->
                    setPhase(id, run, RunPhase.Reading)
                    val prompt = { DefaultPrompt.build(memory.read(), settings.systemPrompt) }
                    val loop = AgentLoop(
                        // Temperature is applied per reply: changing it never reloads the model.
                        model = model.client(settings.temperature.toFloat()),
                        tools = ToolRegistry(deps.tools(memory)),
                        permissions = PermissionPolicy(Approver.AllowAll),
                        config = AgentConfig(
                            systemPrompt = prompt(), systemPromptProvider = prompt, contextCharBudget = settings.contextCharBudget(),
                            think = think, maxTokens = MAX_REPLY_TOKENS, contextTokens = settings.numCtx,
                        ),
                    )
                    loop.run(transcript) { event -> onEvent(id, event) }
                }
            } catch (e: ModelLoadException) {
                fail(id, run, "Could not load the model: ${describe(e.cause ?: e)}")
            }
        }
    }

    private fun fail(id: String, run: ThreadRun, message: String) {
        run.failure = message
        if (activeThread == id) _state.update { it.copy(error = message) }
    }

    private fun launchRun(id: String, run: ThreadRun, body: suspend () -> Unit) {
        run.job = viewModelScope.launch(runDispatcher) {
            var cancelled = false
            try {
                body()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Throwable) {
                // Not just Exception: an Error here would otherwise kill the app and look like a glitch with nothing to report.
                deps.log?.error("run", "the reply failed", e)
                run.failure = describe(e)
                if (activeThread == id) _state.update { it.copy(error = run.failure) }
            } finally {
                run.phase = null
                // A stopped reply must not keep showing "Thinking…".
                run.items = run.items.map { if (it is ChatItem.Assistant && it.thinking) it.copy(thinking = false) else it }
                runs.remove(id)
                if (activeThread == id) updateChat { if (it.threadId == id) it.copy(items = run.items, phase = null, truncated = run.truncated && !cancelled) else it }
                val seen = activeThread == id // looking at it now, so a finished reply is not "new"
                val result = when {
                    cancelled -> RunState.Stopped
                    run.failure != null -> RunState.Failed
                    else -> RunState.Idle
                }
                deps.threads.setRun(id, result, error = if (result == RunState.Failed) run.failure else null, unread = !seen && result == RunState.Idle)
                publish()
            }
        }
    }

    override fun stop() {
        activeThread?.let { runs[it] }?.job?.cancel()
    }

    override fun clearNotes() {
        val id = activeThread ?: return
        deps.threads.memory(id).write("")
        updateChat { it.copy(notes = "") }
    }

    override fun chooseThreadModel(fileName: String) {
        val id = activeThread ?: return
        deps.threads.setModel(id, fileName)
        updateChat { it.copy(model = fileName) }
        _state.update { st -> st.copy(settings = st.settings, threads = deps.threads.list()) }
    }

    private fun persist(threadId: String, message: Message) {
        // The transcript in memory is the open thread's; a reply in another thread only goes to its own file.
        if (threadId == activeThread) history = history + message
        deps.threads.append(threadId, message)
    }

    private fun updateChat(f: (ChatState) -> ChatState) = _state.update { st -> st.copy(chat = st.chat?.let(f)) }

    /** Shows the thread's live items and phase in the open chat. Streaming text is throttled; everything else passes [force]. */
    private fun syncChat(threadId: String, run: ThreadRun, force: Boolean) {
        if (threadId != activeThread) return
        val now = clock()
        if (!force && now - lastPublishMs < PUBLISH_EVERY_MS) {
            // Dropped for now, but the last piece of a burst must not wait for the next event to show up.
            if (trailing?.isActive != true) {
                trailing = viewModelScope.launch(runDispatcher) {
                    delay(PUBLISH_EVERY_MS)
                    syncChat(threadId, run, force = true)
                }
            }
            return
        }
        lastPublishMs = now
        updateChat { if (it.threadId == threadId) it.copy(items = run.items, phase = run.phase) else it }
    }

    private fun setPhase(threadId: String, run: ThreadRun, phase: RunPhase?) {
        if (run.phase == phase) return
        run.phase = phase
        syncChat(threadId, run, force = true)
    }

    private fun onEvent(threadId: String, e: AgentEvent) {
        val run = runs[threadId] ?: ThreadRun() // already removed (deleted thread): events still must not touch another chat
        fun items(f: (List<ChatItem>) -> List<ChatItem>) { run.items = f(run.items) }
        when (e) {
            is AgentEvent.ReasoningDelta -> {
                val now = clock()
                if (run.reasoningStartMs == null) run.reasoningStartMs = now
                items { list ->
                    val last = list.lastOrNull()
                    if (last is ChatItem.Assistant && run.streaming) {
                        list.dropLast(1) + last.copy(reasoning = last.reasoning + e.text, thinking = true)
                    } else {
                        run.streaming = true
                        list + ChatItem.Assistant(ids.incrementAndGet(), "", e.text, thinking = true)
                    }
                }
                pieceArrived(threadId, run, now, force = false)
            }
            is AgentEvent.TextDelta -> {
                val now = clock()
                var answerStarted = false
                items { list ->
                    val last = list.lastOrNull()
                    if (last is ChatItem.Assistant && run.streaming) {
                        answerStarted = last.thinking
                        val thought = if (last.thinking) run.reasoningStartMs?.let { now - it } ?: last.thoughtMs else last.thoughtMs
                        list.dropLast(1) + last.copy(text = last.text + e.text, thinking = false, thoughtMs = thought)
                    } else {
                        run.streaming = true
                        list + ChatItem.Assistant(ids.incrementAndGet(), e.text)
                    }
                }
                if (answerStarted) run.reasoningStartMs = null
                pieceArrived(threadId, run, now, force = answerStarted)
            }
            is AgentEvent.MessageAdded -> {
                persist(threadId, e.message)
                if (e.message.role == "assistant") finalizeAssistant(run, ::items, e.message)
                run.pieces = 0
                run.reasoningStartMs = null
                syncChat(threadId, run, force = true)
            }
            is AgentEvent.ToolStarted -> {
                items { it + ChatItem.ToolCall(ids.incrementAndGet(), e.name, summarizeArgs(e.args), ToolStatus.Running) }
                run.phase = RunPhase.Tool(e.name)
                syncChat(threadId, run, force = true)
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
                // The model reads the tool's answer next.
                run.phase = RunPhase.Reading
                run.pieces = 0
                if ((e.name == "remember" || e.name == "forget") && threadId == activeThread) {
                    updateChat { it.copy(notes = deps.threads.memory(threadId).read()) }
                }
                syncChat(threadId, run, force = true)
            }
            is AgentEvent.Usage -> {
                val tokens = e.completionTokens
                val genMs = e.genMs
                if (tokens != null && tokens > 0 && genMs != null && genMs > 0) {
                    val speed = "%.1f tok/s".format(java.util.Locale.US, tokens * 1000.0 / genMs)
                    val cached = e.cachedTokens?.let { ", $it cached" }.orEmpty()
                    log("reply", "read ${e.promptTokens ?: "?"} tokens in ${secs(e.promptMs)}, wrote $tokens in ${secs(genMs)} ($speed)$cached")
                    if (threadId == activeThread) updateChat { it.copy(speed = speed) }
                    noteSpeed(tokens, genMs)
                }
            }
            is AgentEvent.Finished -> {
                val msg = when (e.reason) {
                    FinishReason.COMPLETED -> null
                    FinishReason.EMPTY_REPLY -> "The model returned an empty reply."
                    FinishReason.MODEL_ERROR -> e.error ?: "The model failed."
                    // Said to the person, but the run itself went fine: the thread is not marked failed.
                    FinishReason.THINKING_LIMIT -> e.error ?: THINKING_LIMIT_MESSAGE
                    FinishReason.TRUNCATED -> null
                }
                val fails = e.reason == FinishReason.EMPTY_REPLY || e.reason == FinishReason.MODEL_ERROR
                run.failure = if (fails) msg else null
                run.truncated = e.reason == FinishReason.TRUNCATED
                run.phase = null
                if (msg != null && threadId == activeThread) _state.update { it.copy(error = msg) }
                if (threadId == activeThread) updateChat { if (it.threadId == threadId) it.copy(truncated = run.truncated) else it }
                syncChat(threadId, run, force = true)
            }
        }
    }

    /** One more piece of streamed text or reasoning: counts it for the live speed and publishes (throttled). */
    private fun pieceArrived(threadId: String, run: ThreadRun, now: Long, force: Boolean) {
        if (run.pieces == 0) run.firstPieceMs = now
        run.pieces++
        val elapsed = now - run.firstPieceMs
        // Pieces are roughly tokens. Say nothing until there is enough to measure.
        val rate = if (run.pieces >= 4 && elapsed >= 300) (run.pieces - 1) * 1000.0 / elapsed else null
        val phase = RunPhase.Writing(rate?.let { Math.round(it * 10) / 10.0 })
        if (run.phase != phase) { run.phase = phase }
        // The first piece of a call shows at once (the phase changes with it); the rest are throttled.
        syncChat(threadId, run, force = force || run.pieces == 1)
    }

    /**
     * The streamed bubble becomes the final message (its reasoning replaces what was streamed); replies that arrived
     * without deltas are added whole. A reply that is only reasoning is kept so the thought can still be read.
     */
    private fun finalizeAssistant(run: ThreadRun, items: ((List<ChatItem>) -> List<ChatItem>) -> Unit, message: Message) {
        val content = message.content
        val reasoning = message.reasoning.orEmpty()
        val keep = content.isNotBlank() || reasoning.isNotBlank()
        items { list ->
            val last = list.lastOrNull()
            when {
                run.streaming && last is ChatItem.Assistant ->
                    list.dropLast(1) + (if (!keep) emptyList() else listOf(
                        last.copy(text = content, reasoning = reasoning, thinking = false, thoughtMs = message.thoughtMs ?: last.thoughtMs),
                    ))
                keep -> list + ChatItem.Assistant(ids.incrementAndGet(), content, reasoning, thinking = false, thoughtMs = message.thoughtMs)
                else -> list
            }
        }
        run.streaming = false
    }

    // --- settings ---

    override fun openSettings() = _state.update { it.copy(screen = Screen.Settings, settingsMessage = null) }

    override fun closeSettings() = _state.update { it.copy(screen = Screen.Threads, settingsMessage = null) }

    override fun saveSettings(settings: AppSettings, hfToken: String) {
        // Saving is the person saying what they want: the GPU switch is no longer "turned off by the app".
        val clean = settings.coerced().copy(gpuTurnedOff = false, gpuTurnedOffNote = "")
        clean.validationError()?.let { msg -> _state.update { it.copy(settingsMessage = msg) }; return }
        deps.settings.save(clean)
        engine.unloadIfSettingsDiffer(clean)
        deps.secrets.put(HF_TOKEN_SECRET, hfToken.trim())
        _state.update { it.copy(settings = clean, hfToken = hfToken.trim(), screen = Screen.Threads, settingsMessage = null) }
    }

    /**
     * Remembers how fast this model wrote, and turns the GPU off by itself when a GPU run comes out slower than the CPU
     * on the same file. On a phone the GPU reads the phone's memory, exactly as the CPU does (2.5 GB per token), so a
     * big model writes no faster there and the extra copying makes it slower: Qwen3 4B measured 3.8 tok/s on an Adreno
     * 810 against 4.9 on the CPU. One slow reply does not decide it: the best speed of each is what counts.
     */
    private fun noteSpeed(tokens: Int, genMs: Long) {
        val name = engine.loadedModelName ?: return
        if (tokens < SPEED_SAMPLE_TOKENS || genMs <= 0) return
        val onGpu = engine.loadedOnGpu
        deps.gpuSpeed.record(name, onGpu, tokens * 1000.0 / genMs)
        // Best against best, so one slow reply (a hot phone, a background download) does not turn it off.
        val cpu = deps.gpuSpeed.cpu(name) ?: return
        val gpu = deps.gpuSpeed.gpu(name) ?: return
        if (!onGpu || gpu >= cpu * GPU_SLOWER) return
        val note = "The GPU wrote at ${speed(gpu)} tok/s on this model; the CPU managed ${speed(cpu)}. " +
            "The GPU shares the phone's memory, so it is slower here: it was turned off."
        log("model", note)
        val next = _state.value.settings.copy(useGpu = false, gpuTurnedOff = true, gpuTurnedOffNote = note)
        deps.settings.save(next)
        engine.unloadIfSettingsDiffer(next)
        _state.update { it.copy(settings = next) }
    }

    private fun speed(tps: Double) = "%.1f".format(java.util.Locale.US, tps)

    // --- models ---

    override fun openModels() {
        _state.update { it.copy(screen = Screen.Models, installed = deps.store.list(), partials = deps.store.partials(), models = it.models.copy(repo = null, files = emptyList(), filesError = null)) }
        if (_state.value.models.results.isEmpty()) searchModels("")
    }

    override fun closeModels() {
        val back = if (activeThread != null) Screen.Chat else Screen.Threads
        _state.update { it.copy(screen = back, error = null, installed = deps.store.list()) }
    }

    override fun searchModels(query: String) {
        _state.update { it.copy(models = it.models.copy(query = query, searching = true, searchError = null)) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val found = deps.hub(_state.value.hfToken.ifBlank { null }).search(query)
                _state.update { it.copy(models = it.models.copy(results = found, searching = false)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                deps.log?.error("hub", "search failed", e)
                _state.update { it.copy(models = it.models.copy(searching = false, searchError = describe(e))) }
            }
        }
    }

    override fun openRepo(id: String) {
        _state.update { it.copy(models = it.models.copy(repo = id, files = emptyList(), filesLoading = true, filesError = null)) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val files = deps.hub(_state.value.hfToken.ifBlank { null }).ggufFiles(id)
                _state.update { st -> if (st.models.repo == id) st.copy(models = st.models.copy(files = files, filesLoading = false)) else st }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                deps.log?.error("hub", "listing $id failed", e)
                _state.update { st -> if (st.models.repo == id) st.copy(models = st.models.copy(filesLoading = false, filesError = describe(e))) else st }
            }
        }
    }

    override fun closeRepo() = _state.update { it.copy(models = it.models.copy(repo = null, files = emptyList(), filesError = null)) }

    override fun download(repoId: String, file: HfFile) {
        val name = ModelStore.localName(repoId, file.path)
        if (downloadJobs[name]?.isActive == true) return
        fun state(p: DownloadProgress?, error: String? = null) = DownloadState(
            name, file.name, p?.fraction ?: 0f, error, p?.bytes ?: 0, p?.total ?: file.sizeBytes, p?.note, repoId, file,
        )
        setDownload(name, state(null))
        downloadJobs[name] = viewModelScope.launch(ioDispatcher) {
            try {
                val hub = deps.hub(_state.value.hfToken.ifBlank { null })
                deps.downloader(hub)
                    .download(hub.downloadUrl(repoId, file.path), deps.store.target(repoId, file.path), file.sizeBytes, file.sha256)
                    .collect { p ->
                        if (p.note != null) log("models", "$name: ${p.note}")
                        setDownload(name, state(p))
                    }
                removeDownload(name)
                refreshStore()
                log("models", "downloaded $name")
            } catch (e: CancellationException) {
                removeDownload(name)
                refreshStore()
                throw e
            } catch (e: Throwable) {
                deps.log?.error("models", "downloading $name failed", e)
                setDownload(name, state(null, error = describe(e)))
                refreshStore()
            }
        }
    }

    override fun downloadRecommended(pick: Recommended) {
        val name = ModelStore.localName(pick.repoId, pick.path)
        if (downloadJobs[name]?.isActive == true || _state.value.models.downloads.containsKey(name)) return
        // Shown at once; the hub lookup below can take a moment.
        setDownload(name, DownloadState(name, modelLabel(name), 0f, null, 0, pick.sizeBytes, null, pick.repoId, null))
        viewModelScope.launch(ioDispatcher) {
            // A repository can be updated, so the current size and checksum are asked for; the built-in ones are the fallback.
            val fresh = try {
                deps.hub(_state.value.hfToken.ifBlank { null }).ggufFiles(pick.repoId).firstOrNull { it.path == pick.path }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log("models", "could not refresh ${pick.repoId}: ${describe(e)}; using the built-in size and checksum")
                null
            }
            removeDownload(name)
            download(pick.repoId, fresh ?: HfFile(pick.path, pick.sizeBytes, pick.sha256))
        }
    }

    private fun refreshStore() = _state.update { it.copy(installed = deps.store.list(), partials = deps.store.partials()) }

    override fun retryDownload(fileName: String) {
        val d = _state.value.models.downloads[fileName] ?: return
        val file = d.file ?: return
        download(d.repoId, file)
    }

    override fun deletePartial(fileName: String) {
        deps.store.deletePartial(fileName)
        refreshStore()
    }

    override fun cancelDownload(fileName: String) { downloadJobs[fileName]?.cancel() }

    override fun dismissDownloadError(fileName: String) = removeDownload(fileName)

    override fun deleteModel(fileName: String) {
        deps.store.file(fileName)?.let { engine.unloadIfFile(it.path) }
        deps.store.delete(fileName)
        refreshStore()
    }

    private fun setDownload(name: String, d: DownloadState) =
        _state.update { it.copy(models = it.models.copy(downloads = it.models.downloads + (name to d))) }

    private fun removeDownload(name: String) =
        _state.update { it.copy(models = it.models.copy(downloads = it.models.downloads - name)) }

    // --- diagnostics ---

    override fun dismissLegacyNotice() {
        deps.dismissLegacyMachines()
        _state.update { it.copy(legacyMachines = emptyList()) }
    }

    override fun dismissCrash() {
        deps.clearCrashReport()
        _state.update { it.copy(crash = null) }
    }

    override fun clearLog() { deps.log?.clear(); deps.clearEngineLog() }

    fun exportLogFile(header: String): File? {
        val log = deps.log ?: return null
        return File(log.file.parentFile, "share.log").also { it.writeText(withEngineLog(log.exportText(header))) }
    }

    fun logText(header: String): String = withEngineLog(deps.log?.exportText(header).orEmpty())

    private fun withEngineLog(text: String): String {
        val engine = deps.engineLog()
        return if (engine.isBlank()) text else "$text\n\n--- model engine ---\n$engine"
    }

    private fun secs(ms: Long?) = if (ms == null) "?" else "%.1fs".format(java.util.Locale.US, ms / 1000.0)

    /** A message a person can act on, including the kind of error when it has no message of its own. */
    private fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(AppDeps.production(context.applicationContext)) }
        }
    }
}

/** Where the native engine appends its warnings and errors. */
fun engineLogFile(context: Context): File = File(context.filesDir, "logs/engine.log").also { it.parentFile?.mkdirs() }
