package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.AppSettings
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.assistant.thread.ThreadMeta
import com.barelyhuman.kamal.data.CpuInfo
import com.barelyhuman.kamal.models.HfFile
import com.barelyhuman.kamal.models.HfModel
import com.barelyhuman.kamal.models.LocalModel

enum class Screen { Threads, Chat, Settings, Models }

/** What a thread in the list needs the person to know. Threads with nothing to flag are absent from the map. */
enum class ThreadStatus { Running, NewReply, Failed, Stopped, Interrupted }

/** What a running reply is doing right now; shown in the chat header while it runs. */
sealed interface RunPhase {
    /** The model is being read from storage into memory (not shown when it is already loaded). */
    data object Loading : RunPhase
    /** The model is reading the conversation (the prompt) before it writes. */
    data object Reading : RunPhase
    /** Text is coming. [tokPerSec] is a live estimate from pieces received, null until there are enough to tell. */
    data class Writing(val tokPerSec: Double?) : RunPhase
    data class Tool(val name: String) : RunPhase
}

/** The word for a phase, e.g. "Writing 6.1 tok/s". */
fun RunPhase.label(): String = when (this) {
    RunPhase.Loading -> "Loading"
    RunPhase.Reading -> "Reading"
    is RunPhase.Writing -> if (tokPerSec != null) "Writing ${"%.1f".format(java.util.Locale.US, tokPerSec)} tok/s" else "Writing"
    is RunPhase.Tool -> toolPhaseWord(name)
}

/** The label without the changing number, so a screen reader announces a phase once, not every update. */
fun RunPhase.spoken(): String = if (this is RunPhase.Writing) "Writing" else label()

fun toolPhaseWord(name: String): String = when (name) {
    "web_search" -> "Searching"
    "web_fetch" -> "Reading a page"
    "remember", "forget" -> "Saving note"
    else -> "Using $name"
}

data class ChatState(
    val threadId: String,
    val title: String,
    /** File name of the model this thread uses. */
    val model: String,
    val items: List<ChatItem>,
    val notes: String,
    /** Speed of the last reply, e.g. "6.2 tok/s". */
    val speed: String? = null,
    /** What the running reply is doing; null when nothing runs. */
    val phase: RunPhase? = null,
    /** Whether the next reply lets a thinking model reason first (the thread's choice, else the app default). */
    val think: Boolean = false,
    /** The last reply was cut off at the reply limit, so Continue is offered under it. */
    val truncated: Boolean = false,
)

/** A model download in progress, or one that failed (kept on screen with its [error] until retried or dismissed). */
data class DownloadState(
    val fileName: String,
    val label: String,
    val progress: Float,
    val error: String? = null,
    val bytes: Long = 0,
    val total: Long = 0,
    /** Set while the download is waiting to try again, e.g. "Connection lost. Retrying (2 of 6)". */
    val note: String? = null,
    /** What to download again if this one failed and the person presses Retry. */
    val repoId: String = "",
    val file: HfFile? = null,
)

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
    /** Downloads that stopped part way and left a .part file taking space; they can be resumed or deleted. */
    val partials: List<LocalModel> = emptyList(),
    /** The phone's total RAM, used to say whether a model fits. 0 when unknown. */
    val totalRamBytes: Long = 0,
    /** The phone's fast cores and what automatic threads means here, for the settings copy. */
    val cpu: CpuInfo = CpuInfo(),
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
