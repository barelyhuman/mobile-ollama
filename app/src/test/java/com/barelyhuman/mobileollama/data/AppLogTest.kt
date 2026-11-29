package com.barelyhuman.mobileollama.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "logs/app.log") }
    private var now = 0L
    private var secrets = listOf<String>()
    private fun log(maxBytes: Long = 256_000) = AppLog(file, knownSecrets = { secrets }, clock = { now }, maxBytes = maxBytes)

    @Test fun `entries are timestamped and tagged`() {
        log().add("do", "create pressed")
        assertEquals("1970-01-01T00:00:00.000Z [do] create pressed\n", file.readText())
    }

    @Test fun `errors include the stack trace`() {
        log().error("do", "creating failed", IllegalStateException("boom"))
        val text = file.readText()
        assertTrue(text, text.contains("creating failed") && text.contains("java.lang.IllegalStateException: boom") && text.contains("AppLogTest"))
    }

    @Test fun `digitalocean tokens are removed`() {
        val token = "dop_v1_" + "0123456789abcdef".repeat(4)
        log().add("do", "token was $token and again $token")
        assertFalse(file.readText().contains("0123456789abcdef"))
        assertTrue(file.readText().contains("[removed]"))
    }

    @Test fun `bearer headers, key=value secrets and private keys are removed`() {
        log().add("net", "Authorization: Bearer abcdefghijklmnop1234 sent")
        log().add("net", "password=hunter2hunter2 token: s3cr3t-value-here")
        log().add("ssh", "key was -----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA\nabc\n-----END RSA PRIVATE KEY----- ok")
        val text = file.readText()
        for (leak in listOf("abcdefghijklmnop1234", "hunter2hunter2", "s3cr3t-value-here", "MIIEowIBAAKCAQEA")) assertFalse("leaked $leak", text.contains(leak))
        assertTrue(text.contains("[private key removed]"))
    }

    @Test fun `any exact secret the app holds is removed, even in an unexpected format`() {
        secrets = listOf("custom-format-secret-123456")
        log().add("x", "the value custom-format-secret-123456 appeared in an error")
        assertFalse(file.readText().contains("custom-format-secret"))
        secrets = listOf("short") // too short to be a real secret and would mangle ordinary words
        log().add("x", "a short word")
        assertTrue(file.readText().contains("a short word"))
    }

    @Test fun `ordinary text, including urls and ids, is left alone`() {
        log().add("do", "Machine created (droplet 3164444); region nyc3; https://203.0.113.9:8443; 64-bit")
        assertTrue(file.readText().contains("Machine created (droplet 3164444); region nyc3; https://203.0.113.9:8443; 64-bit"))
    }

    @Test fun `a large log keeps the newest entries and says older ones were dropped`() {
        val l = log(maxBytes = 2_000)
        repeat(100) { l.add("t", "entry number $it " + "x".repeat(40)) }
        val text = file.readText()
        assertTrue("${text.length} chars", text.length < 3_500)
        assertTrue(text.startsWith("[older entries were dropped]"))
        assertTrue(text.contains("entry number 99"))
        assertFalse(text.contains("entry number 0 "))
    }

    @Test fun `export adds a header and says so when empty`() {
        assertEquals("Mobile Ollama log\nApp 1.0, Android 14\n\n(empty)", log().exportText("App 1.0, Android 14"))
        log().add("a", "hello")
        assertTrue(log().exportText("H").startsWith("Mobile Ollama log\nH\n\n1970-01-01T00:00:00.000Z [a] hello"))
    }

    @Test fun `clearing forgets everything`() {
        val l = log(); l.add("a", "x"); l.clear()
        assertEquals("", l.text())
    }

    @Test fun `a log that cannot be written never throws into the app`() {
        File(tmp.root, "blocked").writeText("a file where a folder is needed")
        AppLog(File(tmp.root, "blocked/app.log")).add("a", "x") // must not throw
    }
}
