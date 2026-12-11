package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.agent.AppSettings

/** Everything the screens can ask for. Default bodies let tests override only what they check. */
interface AppActions {
    fun newThread() {}
    fun chooseWorkspace(workspace: String) {}
    fun dismissWorkspacePicker() {}
    fun createThread(model: String) {}
    fun dismissModelPicker() {}
    fun openThread(id: String) {}
    fun deleteThread(id: String) {}
    fun renameThread(id: String, title: String) {}
    fun closeChat() {}
    fun openSettings() {}
    fun closeSettings() {}
    fun saveSettings(settings: AppSettings, apiKey: String) {}
    fun testConnection(settings: AppSettings, apiKey: String) {}
    /** Applies at once and is saved, so it does not depend on pressing Save (and clears an approval already waiting). */
    fun setAlwaysAllow(on: Boolean) {}
    fun send(text: String) {}
    fun stop() {}
    fun respond(allow: Boolean) {}
    fun clearNotes() {}
    /** Changes the open thread's model; it is saved with the thread and used from the next message. */
    fun chooseThreadModel(model: String) {}
    /** Loads the model list for the chat's model sheet, without opening the new-thread picker. */
    fun loadModels() {}
    /** Deletes the open thread (stopping its run) and goes back to the list. */
    fun deleteOpenThread() {}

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
    // boxd
    fun openBoxd() {}
    fun closeBoxd() {}
    fun connectBoxd(key: String) {}
    fun forgetBoxdKey() {}
    /** [region] is a BoxdRegion id; [vcpu] picks one of BoxdSize.ALL. */
    fun createBoxdMachine(name: String, region: String, vcpu: Int) {}
    fun cancelBoxdSetup() {}
    fun dismissBoxdFailure() {}
    fun deleteBoxdOrphan(id: String) {}
    fun dismissCrash() {}

    // Diagnostics (sharing and copying need an Activity, so the Activity provides those two)
    fun shareLog() {}
    fun copyLog() {}
    fun clearLog() {}
    /** Destroys the machine at its provider (stopping the charges) and removes it from the app. */
    fun deleteMachine(id: String) {}
    fun deleteOrphan(id: Long) {}
}
