package com.barelyhuman.mobileollama.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.barelyhuman.mobileollama.agent.AgentConfig
import com.barelyhuman.mobileollama.agent.AgentEvent
import com.barelyhuman.mobileollama.agent.AgentLoop
import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.Approver
import com.barelyhuman.mobileollama.agent.Args
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.Decision
import com.barelyhuman.mobileollama.agent.DefaultPrompt
import com.barelyhuman.mobileollama.agent.FinishReason
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.OllamaModelClient
import com.barelyhuman.mobileollama.agent.PermissionPolicy
import com.barelyhuman.mobileollama.agent.Tool
import com.barelyhuman.mobileollama.agent.ToolRegistry
import com.barelyhuman.mobileollama.agent.ToolStatus
import com.barelyhuman.mobileollama.agent.Workspace
import com.barelyhuman.mobileollama.agent.fileTools
import com.barelyhuman.mobileollama.agent.memoryTools
import com.barelyhuman.mobileollama.agent.rebuildItems
import com.barelyhuman.mobileollama.agent.summarizeArgs
import com.barelyhuman.mobileollama.agent.thread.FileThreadStore
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import com.barelyhuman.mobileollama.agent.titleFrom
import com.barelyhuman.mobileollama.agent.toolStatusFor
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.KeystoreSecretStore
import com.barelyhuman.mobileollama.data.PrefsSettingsStore
import com.barelyhuman.mobileollama.data.SecretStore
import com.barelyhuman.mobileollama.data.SettingsStore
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
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Everything the ViewModel needs from outside, so tests can run it on the JVM with a scripted model. */
class AppDeps(
    val threads: FileThreadStore,
    val settings: SettingsStore,
    val secrets: SecretStore,
    val modelFactory: (settings: AppSettings, model: String, apiKey: String?) -> ModelClient,
    val listModels: suspend (settings: AppSettings, apiKey: String?) -> List<ModelInfo>,
) {
    companion object {
        fun production(context: Context) = AppDeps(
            threads = FileThreadStore(File(context.filesDir, "threads")),
            settings = PrefsSettingsStore(context),
            secrets = KeystoreSecretStore(context),
            modelFactory = { s, model, key -> OllamaModelClient(s.baseUrl, model, key, s.modelOptions()) },
            listModels = { s, key -> OllamaModelClient(s.baseUrl, "", key).listModels() },
        )
    }
}

private const val DEFAULT_TITLE = "New thread"

class AppViewModel(
    private val deps: AppDeps,
    private val runDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel(), AppActions {
    private val ids = AtomicLong()
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var runJob: Job? = null
    private var approval: CompletableDeferred<Decision>? = null

    /** Transcript of the open thread, sent back to the model each turn (the loop adds the system prompt). */
    @Volatile private var history = listOf<Message>()
    @Volatile private var activeThread: String? = null
    /** True while the last chat item is an assistant message still receiving deltas. */
    @Volatile private var streaming = false

    private fun initialState(): UiState {
        val settings = deps.settings.load().coerced()
        return UiState(
            settings = settings,
            apiKey = deps.secrets.get(Backend(settings.baseUrl).secretName).orEmpty(),
            threads = deps.threads.list(),
        )
    }

    // --- threads ---

    override fun newThread() {
        val s = _state.value
        if (s.needsKey) {
            _state.update { it.copy(screen = Screen.Settings, settingsMessage = "Add your API key to start a thread.") }
            return
        }
        if (s.settings.defaultModel.isNotBlank()) createThread(s.settings.defaultModel) else {
            _state.update { it.copy(modelPickerOpen = true, error = null) }
            loadModels(s.settings, s.apiKey) { msg -> _state.update { it.copy(error = msg) } }
        }
    }

    override fun createThread(model: String) {
        val s = _state.value
        val meta = deps.threads.create(model, s.settings.baseUrl, DEFAULT_TITLE)
        _state.update { it.copy(modelPickerOpen = false) }
        open(meta)
    }

    override fun dismissModelPicker() = _state.update { it.copy(modelPickerOpen = false) }

    override fun openThread(id: String) {
        deps.threads.meta(id)?.let(::open)
    }

    private fun open(meta: ThreadMeta) {
        stop()
        activeThread = meta.id
        history = deps.threads.messages(meta.id)
        streaming = false
        val chat = ChatState(
            threadId = meta.id,
            title = meta.title,
            model = meta.model,
            items = rebuildItems(history) { ids.incrementAndGet() },
            notes = deps.threads.memory(meta.id).read(),
        )
        _state.update { it.copy(screen = Screen.Chat, chat = chat, running = false, pendingApproval = null, error = null) }
    }

    override fun closeChat() {
        stop()
        activeThread = null
        _state.update { it.copy(screen = Screen.Threads, chat = null, running = false, pendingApproval = null, threads = deps.threads.list()) }
    }

    override fun deleteThread(id: String) {
        if (activeThread == id) closeChat()
        deps.threads.delete(id)
        _state.update { it.copy(threads = deps.threads.list()) }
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

    // --- chatting ---

    override fun send(text: String) {
        val s = _state.value
        val chat = s.chat ?: return
        if (text.isBlank() || s.running) return
        val id = chat.threadId
        val settings = s.settings
        val user = Message.user(text.trim())
        persist(id, user)
        if (chat.title == DEFAULT_TITLE) {
            val title = titleFrom(text)
            deps.threads.setTitle(id, title)
            updateChat { it.copy(title = title) }
        }
        _state.update {
            it.copy(running = true, error = null)
        }
        updateChat { it.copy(items = it.items + ChatItem.User(ids.incrementAndGet(), text.trim())) }

        val memory = deps.threads.memory(id)
        val loop = AgentLoop(
            model = deps.modelFactory(settings, chat.model, s.apiKey.ifBlank { null }),
            tools = ToolRegistry(fileTools(Workspace(deps.threads.workspace(id))) + memoryTools(memory)),
            permissions = PermissionPolicy(Approver { tool, args -> askUser(tool, args) }),
            config = AgentConfig(
                systemPrompt = DefaultPrompt.build("workspace", memory.read()),
                systemPromptProvider = { DefaultPrompt.build("workspace", memory.read()) },
                maxSteps = settings.maxSteps,
                contextCharBudget = settings.contextCharBudget(),
            ),
        )
        runJob = viewModelScope.launch(runDispatcher) {
            try {
                loop.run(history) { onEvent(id, it) }
            } catch (e: CancellationException) {
                throw e
            } finally {
                approval = null
                streaming = false
                _state.update { it.copy(running = false, pendingApproval = null) }
            }
        }
    }

    override fun stop() {
        runJob?.cancel()
        runJob = null
    }

    override fun respond(allow: Boolean) {
        approval?.complete(if (allow) Decision.Allow else Decision.Deny())
    }

    private suspend fun askUser(tool: Tool, args: Args): Decision {
        val deferred = CompletableDeferred<Decision>()
        approval = deferred
        _state.update { it.copy(pendingApproval = PendingApproval(tool.name, describe(tool.name, args.toMap()))) }
        try {
            return deferred.await()
        } finally {
            approval = null
            _state.update { it.copy(pendingApproval = null) }
        }
    }

    private fun persist(threadId: String, message: Message) {
        history = history + message
        deps.threads.append(threadId, message)
    }

    private fun updateChat(f: (ChatState) -> ChatState) = _state.update { st -> st.copy(chat = st.chat?.let(f)) }

    private fun onEvent(threadId: String, e: AgentEvent) {
        when (e) {
            is AgentEvent.TextDelta -> updateChat { chat ->
                val last = chat.items.lastOrNull()
                if (last is ChatItem.Assistant && streaming) {
                    chat.copy(items = chat.items.dropLast(1) + last.copy(text = last.text + e.text))
                } else {
                    streaming = true
                    chat.copy(items = chat.items + ChatItem.Assistant(ids.incrementAndGet(), e.text))
                }
            }
            is AgentEvent.MessageAdded -> {
                persist(threadId, e.message)
                if (e.message.role == "assistant") finalizeAssistant(e.message.content)
            }
            is AgentEvent.ToolStarted -> updateChat {
                it.copy(items = it.items + ChatItem.ToolCall(ids.incrementAndGet(), e.name, summarizeArgs(e.args), ToolStatus.Running))
            }
            is AgentEvent.ToolFinished -> {
                updateChat { chat ->
                    val status = toolStatusFor(e.result.output)
                    val idx = chat.items.indexOfLast { it is ChatItem.ToolCall && it.name == e.name && it.status == ToolStatus.Running }
                    val items = if (idx >= 0) {
                        chat.items.toMutableList().also { list -> list[idx] = (list[idx] as ChatItem.ToolCall).copy(status = status, output = e.result.output) }
                    } else {
                        // Rejected before it started (unknown tool, bad arguments): still show it.
                        chat.items + ChatItem.ToolCall(ids.incrementAndGet(), e.name, "", status, e.result.output)
                    }
                    chat.copy(items = items)
                }
                if (e.name == "remember" || e.name == "forget") {
                    val notes = deps.threads.memory(threadId).read()
                    updateChat { it.copy(notes = notes) }
                }
            }
            is AgentEvent.Usage -> Unit
            is AgentEvent.Finished -> {
                val msg = when (e.reason) {
                    FinishReason.COMPLETED -> null
                    FinishReason.MAX_STEPS -> "Stopped: reached the step limit."
                    FinishReason.LOOP -> "Stopped: the model kept repeating the same call."
                    FinishReason.EMPTY_REPLY -> "The model returned an empty reply."
                    FinishReason.MODEL_ERROR -> e.error ?: "Request failed"
                }
                if (msg != null) _state.update { it.copy(error = msg) }
            }
        }
    }

    /** The streamed bubble becomes the final message; replies that arrived without deltas are added whole. */
    private fun finalizeAssistant(content: String) {
        updateChat { chat ->
            val last = chat.items.lastOrNull()
            val items = when {
                streaming && last is ChatItem.Assistant ->
                    chat.items.dropLast(1) + (if (content.isBlank()) emptyList() else listOf(last.copy(text = content)))
                content.isNotBlank() -> chat.items + ChatItem.Assistant(ids.incrementAndGet(), content)
                else -> chat.items
            }
            chat.copy(items = items)
        }
        streaming = false
    }

    private fun describe(tool: String, args: Map<String, Any>): String = when (tool) {
        "edit_file" -> "${args["path"]}\n" + (args["old_string"] as String).lines().joinToString("\n") { "- $it" } +
            "\n" + (args["new_string"] as String).lines().joinToString("\n") { "+ $it" }
        "write_file" -> "${args["path"]}\n" + (args["content"] as String)
        else -> args.entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }.take(600)

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(AppDeps.production(context.applicationContext)) }
        }
    }
}
