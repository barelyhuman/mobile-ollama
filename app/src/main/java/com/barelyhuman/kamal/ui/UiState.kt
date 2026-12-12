package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.AppSettings
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.thread.ThreadMeta
import com.barelyhuman.kamal.models.HfFile
import com.barelyhuman.kamal.models.HfModel
import com.barelyhuman.kamal.models.LocalModel

enum class Screen { Threads, Chat, Settings, Models }

/** What a thread in the list needs the person to know. Threads with nothing to flag are absent from the map. */
enum class ThreadStatus { Running, NewReply, Failed, Stopped, Interrupted }

data class ChatState(
    val threadId: String,
    val title: String,
    /** File name of the model this thread uses. */
    val model: String,
    val items: List<ChatItem>,
    val notes: String,
    /** Speed of the last reply, e.g. "6.2 tok/s". */
    val speed: String? = null,
)

/** A model download in progress, or one that failed (kept on screen with its [error] until retried or dismissed). */
data class DownloadState(val fileName: String, val label: String, val progress: Float, val error: String? = null)

/** Everything on the Models screen: what is installed is in [UiState.installed], the rest is browsing Hugging Face. */
data class ModelsState(
    val query: String = "",
    val results: List<HfModel> = emptyList(),
    val searching: Boolean = false,
    val searchError: String? = null,
    /** The repository whose files are shown, if one is open. */
    val repo: String? = null,
    val files: List<HfFile> = emptyList(),
    val filesLoading: Boolean = false,
    val filesError: String? = null,
    val downloads: Map<String, DownloadState> = emptyMap(),
)

data class UiState(
    val screen: Screen = Screen.Threads,
    val settings: AppSettings = AppSettings(),
    /** The Hugging Face access token, loaded from the encrypted store. Blank when none is set. */
    val hfToken: String = "",
    val threads: List<ThreadMeta> = emptyList(),
    val threadStatus: Map<String, ThreadStatus> = emptyMap(),
    val installed: List<LocalModel> = emptyList(),
    /** The phone's total RAM, used to say whether a model fits. 0 when unknown. */
    val totalRamBytes: Long = 0,
    val chat: ChatState? = null,
    /** Whether the open thread has a reply being written. */
    val running: Boolean = false,
    /** Problem shown in the chat or thread list. */
    val error: String? = null,
    val settingsMessage: String? = null,
    val models: ModelsState = ModelsState(),
    /** Why the app crashed last time, if it did, so it can be shown and copied. */
    val crash: String? = null,
    /** Cloud machines the old version of the app created, which may still be running and billing. */
    val legacyMachines: List<String> = emptyList(),
)
