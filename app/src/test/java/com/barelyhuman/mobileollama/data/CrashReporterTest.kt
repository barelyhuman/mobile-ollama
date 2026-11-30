package com.barelyhuman.mobileollama.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashReporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var file: File
    private var savedHandler: Thread.UncaughtExceptionHandler? = null

    @Before fun setUp() {
        file = File(tmp.root, "files/last-crash.txt")
        savedHandler = Thread.getDefaultUncaughtExceptionHandler()
    }

    @After fun tearDown() = Thread.setDefaultUncaughtExceptionHandler(savedHandler)

    private fun reporter(info: String = "App 1.0, Android 14") = CrashReporter(file, { info }, { 0L })

    @Test fun `nothing is reported when the app did not crash`() {
        assertNull(reporter().pending())
    }

    @Test fun `a crash is saved with when, where, the device and the stack trace`() {
        reporter().record(Thread("worker-1"), IllegalStateException("boom"))
        val text = reporter().pending()!!
        assertTrue(text, text.startsWith("1970-01-01 00:00:00 UTC\nThread: worker-1\nApp 1.0, Android 14\n"))
        assertTrue(text, text.contains("java.lang.IllegalStateException: boom"))
        assertTrue(text, text.contains("CrashReporterTest"))
    }

    @Test fun `clearing forgets it`() {
        val r = reporter()
        r.record(Thread.currentThread(), RuntimeException("x"))
        r.clear()
        assertNull(r.pending())
        assertFalse(file.exists())
    }

    @Test fun `a newer crash replaces an older one and very long traces are cut`() {
        val r = reporter()
        r.record(Thread.currentThread(), RuntimeException("first"))
        r.record(Thread.currentThread(), RuntimeException("second " + "x".repeat(50_000)))
        val text = r.pending()!!
        assertFalse(text.contains("first"))
        assertTrue(text.length < 8_300)
    }

    @Test fun `once installed an uncaught exception is recorded and the previous handler still runs`() {
        var previousSaw: Throwable? = null
        reporter().install { _, e -> previousSaw = e }
        val error = IllegalArgumentException("uncaught")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
        assertEquals(error, previousSaw)
        assertTrue(reporter().pending()!!.contains("uncaught"))
    }

    @Test fun `failing to write the report never hides the original crash`() {
        val unwritable = CrashReporter(File(tmp.root, "a-file-not-a-folder/x.txt").also { File(tmp.root, "a-file-not-a-folder").writeText("") })
        var previousSaw: Throwable? = null
        unwritable.install { _, e -> previousSaw = e }
        val error = RuntimeException("original")
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
        assertEquals(error, previousSaw)
    }
}
