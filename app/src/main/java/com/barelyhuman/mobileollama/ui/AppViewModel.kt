package com.barelyhuman.mobileollama.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.barelyhuman.mobileollama.agent.AgentConfig
import com.barelyhuman.mobileollama.agent.AgentEvent
import com.barelyhuman.mobileollama.agent.AgentLoop
import com.barelyhuman.mobileollama.agent.Approver
import com.barelyhuman.mobileollama.agent.Decision
import com.barelyhuman.mobileollama.agent.DefaultPrompt
import com.barelyhuman.mobileollama.agent.FinishReason
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.OllamaModelClient
import com.barelyhuman.mobileollama.agent.PermissionPolicy
import com.barelyhuman.mobileollama.agent.Tool
import com.barelyhuman.mobileollama.agent.ToolRegistry
import com.barelyhuman.mobileollama.agent.Workspace
import com.barelyhuman.mobileollama.agent.fileTools
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong

enum class ToolStatus { Running, Done, Error }

sealed interface ChatItem {
    val id: Long
    data class User(override val id: Long, val text: String) : ChatItem
    data class Assistant(override val id: Long, val text: String) : ChatItem
    data class ToolCall(
        override val id: Long,
        val name: String,
        val summary: String,
        val status: ToolStatus,
        val output: String? = null,
    ) : ChatItem
}

data class PendingApproval(val toolName: String, val preview: String)

data class UiState(
    val backend: Backend = Backend.OllamaCloud,
    val apiKey: String = "",
    val models: List<ModelInfo> = emptyList(),
    val loadingModels: Boolean = false,
    val selectedModel: String? = null,
    val items: List<ChatItem> = emptyList(),
    val running: Boolean = false,
    val pendingApproval: PendingApproval? = null,
    val error: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val secrets = SecretStore(app)
    private val workspaceDir = File(app.filesDir, "workspace").apply { mkdirs() }
    private val ids = AtomicLong()
    private val _state = MutableStateFlow(
        UiState(apiKey = secrets.get(keyName(Backend.OllamaCloud)).orEmpty()),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var runJob: Job? = null
    private var approval: CompletableDeferred<Decision>? = null

    /** Transcript sent back to the model each turn (the loop adds the system prompt itself). */
    @Volatile private var history = listOf<Message>()

    fun setApiKey(key: String) = _state.update { it.copy(apiKey = key.trim(), error = null) }

    fun connect() {
        val s = _state.value
        s.backend.validate(s.apiKey)?.let { msg -> _state.update { it.copy(error = msg) }; return }
        secrets.put(keyName(s.backend), s.apiKey)
        _state.update { it.copy(loadingModels = true, error = null) }
        viewModelScope.launch {
            try {
                val models = OllamaModelClient(s.backend.baseUrl, "", s.apiKey.ifBlank { null }).listModels().sortedBy { it.name }
                _state.update { it.copy(models = models, loadingModels = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loadingModels = false, error = e.message ?: "Could not connect") }
            }
        }
    }

    fun openChat(model: String) {
        history = emptyList()
        _state.update { it.copy(selectedModel = model, items = emptyList(), running = false, pendingApproval = null, error = null) }
    }

    fun closeChat() {
        stop()
        _state.update { it.copy(selectedModel = null) }
    }

    fun respond(allow: Boolean) {
        approval?.complete(if (allow) Decision.Allow else Decision.Deny())
    }

    fun send(text: String) {
        val s = _state.value
        val model = s.selectedModel ?: return
        if (text.isBlank() || s.running) return
        val userMessage = Message.user(text.trim())
        history = history + userMessage
        _state.update { it.copy(items = it.items + ChatItem.User(ids.incrementAndGet(), text.trim()), running = true, error = null) }

        val client = OllamaModelClient(s.backend.baseUrl, model, s.apiKey.ifBlank { null })
        val ws = Workspace(workspaceDir)
        val loop = AgentLoop(
            model = client,
            tools = ToolRegistry(fileTools(ws)),
            permissions = PermissionPolicy(Approver { tool, args -> askUser(tool, args) }),
            config = AgentConfig(DefaultPrompt.build("workspace")),
        )
        runJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                loop.run(history, ::onEvent)
            } catch (e: CancellationException) {
                throw e
            } finally {
                approval = null
                streaming = false
                _state.update { it.copy(running = false, pendingApproval = null) }
            }
        }
    }

    fun stop() {
        runJob?.cancel()
        runJob = null
    }

    private suspend fun askUser(tool: Tool, args: com.barelyhuman.mobileollama.agent.Args): Decision {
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

    private fun onEvent(e: AgentEvent) {
        when (e) {
            is AgentEvent.TextDelta -> _state.update { st ->
                val last = st.items.lastOrNull()
                val items = if (last is ChatItem.Assistant && streaming) {
                    st.items.dropLast(1) + last.copy(text = last.text + e.text)
                } else {
                    streaming = true
                    st.items + ChatItem.Assistant(ids.incrementAndGet(), e.text)
                }
                st.copy(items = items)
            }
            is AgentEvent.MessageAdded -> {
                history = history + e.message
                if (e.message.role == "assistant") finalizeAssistant(e.message.content)
            }
            is AgentEvent.ToolStarted -> _state.update {
                it.copy(items = it.items + ChatItem.ToolCall(ids.incrementAndGet(), e.name, summarize(e.args), ToolStatus.Running))
            }
            is AgentEvent.ToolFinished -> _state.update { st ->
                val status = if (e.result.isError) ToolStatus.Error else ToolStatus.Done
                val idx = st.items.indexOfLast { it is ChatItem.ToolCall && it.name == e.name && it.status == ToolStatus.Running }
                val items = if (idx >= 0) {
                    st.items.toMutableList().also { list -> list[idx] = (list[idx] as ChatItem.ToolCall).copy(status = status, output = e.result.output) }
                } else {
                    // Rejected before it started (unknown tool, bad arguments): still show it.
                    st.items + ChatItem.ToolCall(ids.incrementAndGet(), e.name, "", status, e.result.output)
                }
                st.copy(items = items)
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

    /** True while the last item is an assistant message still receiving deltas. */
    @Volatile private var streaming = false

    /** The streamed bubble becomes the final message; text-only fallback replies had no deltas. */
    private fun finalizeAssistant(content: String) {
        _state.update { st ->
            val last = st.items.lastOrNull()
            val items = when {
                streaming && last is ChatItem.Assistant -> st.items.dropLast(1) + (if (content.isBlank()) emptyList() else listOf(last.copy(text = content)))
                content.isNotBlank() -> st.items + ChatItem.Assistant(ids.incrementAndGet(), content)
                else -> st.items
            }
            st.copy(items = items)
        }
        streaming = false
    }

    private fun summarize(args: kotlinx.serialization.json.JsonObject): String =
        args.entries.joinToString(", ") { (k, v) ->
            val text = (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()
            "$k=${text.replace("\n", "⏎").take(48)}"
        }

    private fun describe(tool: String, args: Map<String, Any>): String = when (tool) {
        "edit_file" -> "${args["path"]}\n" + (args["old_string"] as String).lines().joinToString("\n") { "- $it" } +
            "\n" + (args["new_string"] as String).lines().joinToString("\n") { "+ $it" }
        "write_file" -> "${args["path"]}\n" + (args["content"] as String)
        else -> args.entries.joinToString("\n") { "${it.key}: ${it.value}" }
    }.take(600)

    private fun keyName(backend: Backend) = "api-key:${backend.id}"
}
