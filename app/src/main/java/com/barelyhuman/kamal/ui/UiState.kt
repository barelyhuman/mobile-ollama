package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.agent.AppSettings
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.ModelInfo
import com.barelyhuman.kamal.agent.thread.DEVICE_WORKSPACE
import com.barelyhuman.kamal.agent.thread.ThreadMeta
import com.barelyhuman.kamal.bootstrap.SshAuth
import com.barelyhuman.kamal.bootstrap.boxd.BoxdRegion
import com.barelyhuman.kamal.bootstrap.boxd.BoxdSize
import com.barelyhuman.kamal.bootstrap.digitalocean.DoRegion
import com.barelyhuman.kamal.bootstrap.digitalocean.DoSize
import com.barelyhuman.kamal.data.Backend
import com.barelyhuman.kamal.data.BoxdOrphan
import com.barelyhuman.kamal.data.RemoteEnvironment

enum class Screen { Threads, Settings, Chat, RemoteSetup, DigitalOceanSetup, BoxdSetup }

/** What a thread in the list needs the person to know. Threads with nothing to flag are absent from the map. */
enum class ThreadStatus { NeedsApproval, Running, NewReply, Failed, Stopped, Interrupted }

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

/** Creating a machine at boxd. The API key lives in the SecretStore, never here. */
data class BoxdState(
    val loading: Boolean = false,
    /** The key was accepted and the regions loaded, so the person can choose. */
    val connected: Boolean = false,
    val hasSavedKey: Boolean = false,
    /** Home region first. A region with `enabled = false` is shown but cannot be chosen (the org must enable it). */
    val regions: List<BoxdRegion> = emptyList(),
    val sizes: List<BoxdSize> = BoxdSize.ALL,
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
    /** Why the model list could not be loaded for the chat's model sheet. */
    val modelsError: String? = null,
    val modelPickerOpen: Boolean = false,
    val workspacePickerOpen: Boolean = false,
    val chat: ChatState? = null,
    val threadStatus: Map<String, ThreadStatus> = emptyMap(),
    /** Whether the open thread has a run going, and its approval waiting. Both follow the open thread only. */
    val running: Boolean = false,
    val pendingApproval: PendingApproval? = null,
    /** Problem shown in the chat or thread list. */
    val error: String? = null,
    /** Result of Save / Test connection on the settings screen. */
    val settingsMessage: String? = null,
    /** Result of testing or removing a remote machine. */
    val environmentMessage: String? = null,
    /** Droplets the app could not delete; they may still be billing. */
    val orphanDroplets: List<Long> = emptyList(),
    val setup: SetupState = SetupState(),
    val digitalOcean: DigitalOceanState = DigitalOceanState(),
    val boxd: BoxdState = BoxdState(),
    /** boxd machines the app could not delete; they may still be billing. */
    val orphanBoxd: List<BoxdOrphan> = emptyList(),
    /** Why the app crashed last time, if it did, so it can be shown and copied. */
    val crash: String? = null,
) {
    val needsKey: Boolean get() = Backend(settings.baseUrl).needsApiKey && apiKey.isBlank()
}
