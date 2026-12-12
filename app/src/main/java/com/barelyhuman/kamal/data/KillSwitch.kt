package com.barelyhuman.kamal.data

import android.os.Process

/**
 * Ends the app's process when the person closes it, so a model that is too heavy for the phone cannot keep running
 * (and keep the CPU busy and gigabytes of RAM held) with nothing on screen. Killing the process is the one thing that
 * is guaranteed to stop native inference mid-calculation and give the memory back at once.
 *
 * The view model registers a function that marks running replies as stopped first, so the thread list is accurate
 * the next time the app opens; downloads simply resume from their .part files.
 */
object KillSwitch {
    @Volatile private var stopWork: (() -> Unit)? = null

    /** Replaced in tests, where there is no real process to kill. */
    @Volatile var kill: () -> Unit = { Process.killProcess(Process.myPid()) }

    fun register(stop: () -> Unit) { stopWork = stop }

    fun unregister(stop: () -> Unit) { if (stopWork === stop) stopWork = null }

    /** Stops what is running, then kills the process. Never throws: the kill must happen even if the cleanup fails. */
    fun engage(reason: String) {
        try { stopWork?.invoke() } catch (_: Throwable) { /* the process is about to end */ }
        kill()
    }
}
