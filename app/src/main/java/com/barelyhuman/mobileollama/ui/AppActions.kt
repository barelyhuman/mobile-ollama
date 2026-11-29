package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings

/** Everything the screens can ask for. Default bodies let tests override only what they check. */
interface AppActions {
    fun newThread() {}
    fun createThread(model: String) {}
    fun dismissModelPicker() {}
    fun openThread(id: String) {}
    fun deleteThread(id: String) {}
    fun closeChat() {}
    fun openSettings() {}
    fun closeSettings() {}
    fun saveSettings(settings: AppSettings, apiKey: String) {}
    fun testConnection(settings: AppSettings, apiKey: String) {}
    fun send(text: String) {}
    fun stop() {}
    fun respond(allow: Boolean) {}
    fun clearNotes() {}
}
