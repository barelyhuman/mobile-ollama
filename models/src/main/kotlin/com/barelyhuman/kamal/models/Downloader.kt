package com.barelyhuman.kamal.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** [note] says what is happening when it is not plain progress, for example that the connection dropped and is being retried. */
data class DownloadProgress(val bytes: Long, val total: Long, val note: String? = null) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/** A failure that trying again cannot fix (out of storage, a corrupt file). Anything else that goes wrong on the network is retried. */
private class PermanentDownloadException(message: String) : IOException(message)

/** The server closed the connection before the whole file arrived. */
private class ShortDownloadException(message: String) : IOException(message)

/**
 * Downloads one file to `<target>.part`, resuming from what is already there, checks its SHA-256 when one is
 * known, then renames it into place.
 *
 * A dropped connection (common on a phone, and certain for a multi-gigabyte file) is retried up to [maxRetries]
 * times, each time resuming where the file stopped, after a growing pause. Errors that retrying cannot fix are thrown
 * at once. The .part file is always kept after a failure so a later attempt resumes too.
 */
class Downloader(
    private val hub: HuggingFaceClient,
    private val http: OkHttpClient = HuggingFaceClient.defaultHttp.newBuilder().readTimeout(60, TimeUnit.SECONDS).build(),
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val maxRetries: Int = 6,
    /** Pause before retry number [attempt] (1-based), in milliseconds: 2 s, 4 s, 8 s ... up to 30 s. */
    private val backoffMs: (attempt: Int) -> Long = { minOf(2_000L shl (it - 1), 30_000L) },
) {
    fun download(url: HttpUrl, target: File, expectedSize: Long, sha256: String?): Flow<DownloadProgress> = flow {
        val part = File(target.parentFile, target.name + ".part")
        part.parentFile.mkdirs()
        if (expectedSize > 0 && part.isFile && part.length() > expectedSize) part.delete()

        var attempt = 0
        while (true) {
            try {
                transfer(url, part, expectedSize)
                break
            } catch (e: PermanentDownloadException) {
                throw e
            } catch (e: HuggingFaceException) {
                // 429 and 5xx are the server having a moment; a login, permission or missing-file error will not change.
                if (e.status !in RETRYABLE_STATUS || attempt >= maxRetries) throw e
                attempt++
                retryPause(part, expectedSize, attempt, "The server is busy")
            } catch (e: IOException) {
                if (attempt >= maxRetries) throw e
                attempt++
                retryPause(part, expectedSize, attempt, "Connection lost")
            }
        }

        if (!currentCoroutineContext().isActive) return@flow
        if (sha256 != null && !sha256Of(part).equals(sha256, ignoreCase = true)) {
            part.delete()
            throw PermanentDownloadException("The downloaded file does not match its checksum and was deleted. Try again.")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw PermanentDownloadException("Could not move the finished download into place.")
        emit(DownloadProgress(target.length(), target.length()))
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<DownloadProgress>.retryPause(part: File, expectedSize: Long, attempt: Int, why: String) {
        emit(DownloadProgress(if (part.isFile) part.length() else 0, expectedSize, "$why. Retrying ($attempt of $maxRetries)"))
        delay(backoffMs(attempt))
    }

    /** One attempt: ask for the rest of the file and append it. Returns when the file is complete; throws when it is not. */
    private suspend fun FlowCollector<DownloadProgress>.transfer(url: HttpUrl, part: File, expectedSize: Long) {
        var have = if (part.isFile) part.length() else 0L
        if (expectedSize > 0 && have >= expectedSize) return // everything is already there

        if (expectedSize > 0) {
            val missing = expectedSize - have
            if (freeSpace(part.parentFile) < missing + MARGIN) {
                throw PermanentDownloadException("Not enough free storage: need ${missing / 1_000_000} MB more.")
            }
        }

        val request = hub.authorized(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val call = http.newCall(request)
        try {
            call.execute().use { r ->
                if (r.code == 416) return // the server says we already have it all
                if (!r.isSuccessful) throw HuggingFaceException(HuggingFaceClient.describe(r.code), r.code)
                // A server that ignores Range sends the whole file again; start over rather than corrupt the file.
                if (have > 0 && r.code != 206) { part.delete(); have = 0 }
                val total = if (expectedSize > 0) expectedSize else have + (r.body?.contentLength() ?: -1L)
                emit(DownloadProgress(have, total))
                RandomAccessFile(part, "rw").use { out ->
                    out.seek(have)
                    val source = r.body!!.source()
                    val buf = ByteArray(64 * 1024)
                    var lastEmit = have
                    while (currentCoroutineContext().isActive) {
                        val n = source.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        if (have - lastEmit >= 512 * 1024) { emit(DownloadProgress(have, total)); lastEmit = have }
                    }
                }
            }
        } finally {
            call.cancel()
        }
        if (!currentCoroutineContext().isActive) return
        if (expectedSize > 0 && part.length() < expectedSize) {
            throw ShortDownloadException("The connection closed early (${part.length()} of $expectedSize bytes).")
        }
        if (expectedSize > 0 && part.length() > expectedSize) {
            part.delete()
            throw PermanentDownloadException("The file is larger than Hugging Face says it should be. It was deleted; try again.")
        }
    }

    companion object {
        private const val MARGIN = 256L * 1024 * 1024
        private val RETRYABLE_STATUS = setOf(429, 500, 502, 503, 504)

        fun sha256Of(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
