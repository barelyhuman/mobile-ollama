package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.assistant.AppSettings
import com.barelyhuman.kamal.models.HfFile

/** Everything the screens can ask for. Default bodies let tests override only what they check. */
interface AppActions {
    // Threads
    /** Starts a thread with the default model, or opens the Models screen if none is downloaded yet. */
    fun newThread() {}
    fun openThread(id: String) {}
    fun deleteThread(id: String) {}
    fun renameThread(id: String, title: String) {}
    fun closeChat() {}
    /** Deletes the open thread (stopping its reply) and goes back to the list. */
    fun deleteOpenThread() {}

    // Chat
    fun send(text: String) {}
    /** Asks the model to carry on after a reply that was cut off at the reply limit. Not shown as something the person said. */
    fun continueReply() {}
    /** Turns thinking on or off for the open thread. */
    fun setThink(on: Boolean) {}
    fun stop() {}
    fun clearNotes() {}
    /** Changes the open thread's model; it is saved with the thread and used from the next message. */
    fun chooseThreadModel(fileName: String) {}

    // Settings
    fun openSettings() {}
    fun closeSettings() {}
    fun saveSettings(settings: AppSettings, hfToken: String) {}

    // Models
    fun openModels() {}
    fun closeModels() {}
    fun searchModels(query: String) {}
    fun openRepo(id: String) {}
    fun closeRepo() {}
    fun download(repoId: String, file: HfFile) {}
    /** Downloads a suggested model, first asking Hugging Face for its current size and checksum. */
    fun downloadRecommended(pick: com.barelyhuman.kamal.models.Recommended) {}
    fun cancelDownload(fileName: String) {}
    /** Tries a failed download again; it resumes from what is already on disk. */
    fun retryDownload(fileName: String) {}
    /** Deletes the leftover of a download that stopped part way. */
    fun deletePartial(fileName: String) {}
    fun dismissDownloadError(fileName: String) {}
    fun deleteModel(fileName: String) {}

    // Diagnostics (sharing and copying need an Activity, so the Activity provides those two)
    fun dismissCrash() {}
    fun dismissLegacyNotice() {}
    fun shareLog() {}
    fun copyLog() {}
    fun clearLog() {}
}
