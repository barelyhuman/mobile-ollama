package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings

/** Everything the screens can ask for. Default bodies let tests override only what they check. */
interface AppActions {
    fun newThread() {}
    fun chooseWorkspace(workspace: String) {}
    fun dismissWorkspacePicker() {}
    fun createThread(model: String) {}
    fun dismissModelPicker() {}

    // Changing a thread's model, and loading the list of models
    fun openChatModelPicker() {}
    fun closeChatModelPicker() {}
    fun setThreadModel(model: String) {}
    fun refreshModels() {}
    fun openThread(id: String) {}
    fun deleteThread(id: String) {}
    fun renameThread(id: String, title: String) {}
    fun closeChat() {}
    fun openSettings() {}
    fun closeSettings() {}
    fun saveSettings(settings: AppSettings, apiKey: String) {}
    fun testConnection(settings: AppSettings, apiKey: String) {}
    fun send(text: String) {}
    fun stop() {}
    fun respond(allow: Boolean) {}
    fun clearNotes() {}

    // Remote workspaces
    fun openRemoteSetup() {}
    fun closeRemoteSetup() {}
    fun startRemoteSetup(form: SetupForm) {}
    fun answerHostKey(trust: Boolean) {}
    fun testEnvironment(id: String) {}
    fun removeEnvironment(id: String) {}

    // DigitalOcean
    fun openDigitalOcean() {}
    fun closeDigitalOcean() {}
    fun connectDigitalOcean(token: String) {}
    fun forgetDigitalOceanToken() {}
    fun createDigitalOceanMachine(name: String, region: String, size: String) {}
    fun cancelDigitalOceanSetup() {}
    /** Leaves the failure view and goes back to choosing a region and size. */
    fun dismissDigitalOceanFailure() {}
    fun dismissCrash() {}

    // Diagnostics (sharing and copying need an Activity, so the Activity provides those two)
    fun shareLog() {}
    fun copyLog() {}
    fun clearLog() {}
    /** Destroys the machine at its provider (stopping the charges) and removes it from the app. */
    fun deleteMachine(id: String) {}
}
