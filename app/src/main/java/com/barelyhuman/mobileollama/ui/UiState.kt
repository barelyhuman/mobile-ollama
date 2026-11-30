package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.thread.DEVICE_WORKSPACE
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.bootstrap.digitalocean.DoRegion
import com.barelyhuman.mobileollama.bootstrap.digitalocean.DoSize
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.RemoteEnvironment

enum class Screen { Threads, Settings, Chat, RemoteSetup, DigitalOceanSetup }

data class PendingApproval(val toolName: String, val preview: String)

data class ChatState(
    val threadId: String,
    val title: String,
    val model: String,
    val items: List<ChatItem>,
    val notes: String,
    /** "device" or "remote:<environment id>". */
    val workspace: String = DEVICE_WORKSPACE,
    val workspaceLabel: String = "This phone",
)

/** What the person typed to set up a machine. Lives only for the duration of setup and is never saved. */
class SetupForm(
    val name: String,
    val host: String,
    val sshPort: Int,
    val user: String,
    val auth: SshAuth,
    val httpsPort: Int,
) {
    // Never print credentials, even by accident in a log or a test failure.
    override fun toString() = "SetupForm($user@$host:$sshPort)"
}

data class HostKeyPrompt(val host: String, val algorithm: String, val fingerprint: String)

data class SetupState(
    val running: Boolean = false,
    val log: List<String> = emptyList(),
    val hostKeyPrompt: HostKeyPrompt? = null,
    val error: String? = null,
    /** Set up fine, but the phone could not reach it yet (usually a firewall). */
    val warning: String? = null,
    val finished: Boolean = false,
)

/** Creating a machine at DigitalOcean. The account token lives in the SecretStore, never here. */
data class DigitalOceanState(
    val loading: Boolean = false,
    /** Regions and sizes were loaded, so the token works and the person can choose. */
    val connected: Boolean = false,
    val hasSavedToken: Boolean = false,
    val regions: List<DoRegion> = emptyList(),
    val sizes: List<DoSize> = emptyList(),
    val creating: Boolean = false,
    val log: List<String> = emptyList(),
    val error: String? = null,
    val warning: String? = null,
    val finished: Boolean = false,
    /** Creating the machine was attempted and did not work. The log and error stay on screen until dismissed. */
    val failed: Boolean = false,
)

data class UiState(
    val screen: Screen = Screen.Threads,
    val settings: AppSettings = AppSettings(),
    val apiKey: String = "",
    val threads: List<ThreadMeta> = emptyList(),
    val environments: List<RemoteEnvironment> = emptyList(),
    val models: List<ModelInfo> = emptyList(),
    val loadingModels: Boolean = false,
    val modelPickerOpen: Boolean = false,
    /** The picker under a chat's header, for switching that thread's model. */
    val chatModelPickerOpen: Boolean = false,
    /** Why the model list could not be loaded. Kept apart from [error], which belongs to the chat or thread list. */
    val modelsError: String? = null,
    val workspacePickerOpen: Boolean = false,
    val chat: ChatState? = null,
    val running: Boolean = false,
    val pendingApproval: PendingApproval? = null,
    /** Problem shown in the chat or thread list. */
    val error: String? = null,
    /** Result of Save / Test connection on the settings screen. */
    val settingsMessage: String? = null,
    /** Result of testing or removing a remote machine. */
    val environmentMessage: String? = null,
    val setup: SetupState = SetupState(),
    val digitalOcean: DigitalOceanState = DigitalOceanState(),
    /** Why the app crashed last time, if it did, so it can be shown and copied. */
    val crash: String? = null,
) {
    val needsKey: Boolean get() = Backend(settings.baseUrl).needsApiKey && apiKey.isBlank()
}
