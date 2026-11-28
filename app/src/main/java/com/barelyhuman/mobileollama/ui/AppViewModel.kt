package com.barelyhuman.mobileollama.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.ChatMessage
import com.barelyhuman.mobileollama.data.ModelInfo
import com.barelyhuman.mobileollama.data.OllamaClient
import com.barelyhuman.mobileollama.data.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiState(
    val backend: Backend = Backend.OllamaCloud,
    val apiKey: String = "",
    val models: List<ModelInfo> = emptyList(),
    val loadingModels: Boolean = false,
    val selectedModel: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val streamingReply: String? = null,
    val error: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val secrets = SecretStore(app)
    private val _state = MutableStateFlow(
        UiState(apiKey = secrets.get(keyName(Backend.OllamaCloud)).orEmpty()),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var chatJob: Job? = null

    private fun client(s: UiState) = OllamaClient(s.backend.baseUrl, s.apiKey.ifBlank { null })

    fun setApiKey(key: String) = _state.update { it.copy(apiKey = key.trim(), error = null) }

    fun connect() {
        val s = _state.value
        s.backend.validate(s.apiKey)?.let { msg -> _state.update { it.copy(error = msg) }; return }
        secrets.put(keyName(s.backend), s.apiKey)
        _state.update { it.copy(loadingModels = true, error = null) }
        viewModelScope.launch {
            try {
                val models = client(s).listModels().sortedBy { it.name }
                _state.update { it.copy(models = models, loadingModels = false) }
            } catch (e: Exception) {
                _state.update { it.copy(loadingModels = false, error = e.message ?: "Could not connect") }
            }
        }
    }

    fun openChat(model: String) =
        _state.update { it.copy(selectedModel = model, messages = emptyList(), streamingReply = null, error = null) }

    fun closeChat() {
        stop()
        _state.update { it.copy(selectedModel = null) }
    }

    fun send(text: String) {
        val s = _state.value
        val model = s.selectedModel ?: return
        if (text.isBlank() || s.streamingReply != null) return
        val history = s.messages + ChatMessage("user", text.trim())
        _state.update { it.copy(messages = history, streamingReply = "", error = null) }
        chatJob = viewModelScope.launch {
            val reply = StringBuilder()
            try {
                client(s).chat(model, history).collect { chunk ->
                    chunk.message?.content?.let { reply.append(it) }
                    _state.update { it.copy(streamingReply = reply.toString()) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Request failed") }
            } finally {
                // Keep whatever arrived, even if the user stopped or the stream failed midway.
                _state.update {
                    val kept = if (reply.isNotEmpty()) it.messages + ChatMessage("assistant", reply.toString()) else it.messages
                    it.copy(messages = kept, streamingReply = null)
                }
            }
        }
    }

    fun stop() {
        chatJob?.cancel()
        chatJob = null
    }

    private fun keyName(backend: Backend) = "api-key:${backend.id}"
}
