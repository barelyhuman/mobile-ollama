package com.barelyhuman.mobileollama.data

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Remembers why the app last crashed so it can be shown (and copied) the next time it opens. Without it a crash
 * looks like the screen "glitching" with nothing to report. The file stays on the phone; nothing is sent anywhere.
 */
class CrashReporter(
    private val file: File,
    /** App and device details worth having in a report, e.g. version and Android version. */
    private val info: () -> String = { "" },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** Records every uncaught crash, then lets the previous handler (which ends the process) run as usual. */
    fun install(previous: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler()) {
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun record(thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(clock()))
        file.parentFile?.mkdirs()
        file.writeText("$time\nThread: ${thread.name}\n${info()}\n\n${trace.take(MAX_CHARS)}")
    }

    /** The saved report, or null if the app did not crash last time. */
    fun pending(): String? = file.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }

    fun clear() { file.delete() }

    private companion object {
        const val MAX_CHARS = 8_000
    }
}
