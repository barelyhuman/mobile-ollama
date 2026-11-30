package com.barelyhuman.mobileollama.data

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A plain-text log of what the app did, kept on the phone so it can be sent to someone who needs to see why
 * something failed. Anything that looks like a secret is removed before it is written: API tokens, bearer headers,
 * private keys, and any exact secret value the app currently holds.
 */
class AppLog(
    val file: File,
    /** Secrets the app holds right now (tokens, keys), removed from anything written. Read each time, so new ones are covered. */
    private val knownSecrets: () -> List<String> = { emptyList() },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxBytes: Long = 256_000,
) {
    @Synchronized fun add(tag: String, message: String) {
        runCatching {
            file.parentFile?.mkdirs()
            trimIfLarge()
            file.appendText("${stamp()} [$tag] ${redact(message)}\n")
        }
    }

    fun error(tag: String, message: String, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString().trim().take(6_000)
        add(tag, "$message\n$trace")
    }

    @Synchronized fun text(): String = if (file.isFile) file.readText() else ""

    @Synchronized fun clear() { file.delete() }

    /** The log with a header saying which build and device it came from, ready to send. */
    fun exportText(header: String): String = "Mobile Ollama log\n$header\n\n${text().ifBlank { "(empty)" }}"

    fun redact(text: String): String {
        var out = text
        for (secret in knownSecrets()) if (secret.length >= 8) out = out.replace(secret, "[removed]")
        return PATTERNS.fold(out) { acc, (regex, replacement) -> regex.replace(acc, replacement) }
    }

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(clock()))

    /** Keeps the newest half when the file grows too large. */
    private fun trimIfLarge() {
        if (!file.isFile || file.length() <= maxBytes) return
        val keep = file.readText().takeLast((maxBytes / 2).toInt())
        file.writeText("[older entries were dropped]\n" + keep.substringAfter('\n'))
    }

    private companion object {
        val PATTERNS = listOf(
            Regex("dop_v1_[A-Za-z0-9]{16,}") to "[removed]",
            Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}") to "$1[removed]",
            Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----") to "[private key removed]",
            Regex("(?i)(token|password|passphrase|secret)(\\s*[=:]\\s*)\\S{6,}") to "$1$2[removed]",
        )
    }
}
