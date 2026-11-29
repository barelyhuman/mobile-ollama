package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import com.barelyhuman.mobileollama.data.Backend

enum class Screen { Threads, Settings, Chat }

data class PendingApproval(val toolName: String, val preview: String)

data class ChatState(
    val threadId: String,
    val title: String,
    val model: String,
    val items: List<ChatItem>,
    val notes: String,
)

data class UiState(
    val screen: Screen = Screen.Threads,
    val settings: AppSettings = AppSettings(),
    val apiKey: String = "",
    val threads: List<ThreadMeta> = emptyList(),
    val models: List<ModelInfo> = emptyList(),
    val loadingModels: Boolean = false,
    val modelPickerOpen: Boolean = false,
    val chat: ChatState? = null,
    val running: Boolean = false,
    val pendingApproval: PendingApproval? = null,
    /** Problem shown in the chat or thread list. */
    val error: String? = null,
    /** Result of Save / Test connection on the settings screen. */
    val settingsMessage: String? = null,
) {
    val needsKey: Boolean get() = Backend(settings.baseUrl).needsApiKey && apiKey.isBlank()
}
