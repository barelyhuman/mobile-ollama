package com.barelyhuman.kamal.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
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

data class DownloadProgress(val bytes: Long, val total: Long) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Downloads one file to `<target>.part`, resuming from what is already there, checks its SHA-256 when one is
 * known, then renames it into place. No retries: a failure leaves the .part file so the next try resumes.
 */
class Downloader(
    private val hub: HuggingFaceClient,
    private val http: OkHttpClient = HuggingFaceClient.defaultHttp.newBuilder().readTimeout(60, TimeUnit.SECONDS).build(),
    private val freeSpace: (File) -> Long = { it.usableSpace },
) {
    fun download(url: HttpUrl, target: File, expectedSize: Long, sha256: String?): Flow<DownloadProgress> = flow {
        val part = File(target.parentFile, target.name + ".part")
        part.parentFile.mkdirs()
        var have = if (part.isFile) part.length() else 0L
        if (expectedSize > 0 && have > expectedSize) { part.delete(); have = 0 }

        if (expectedSize > 0 && have < expectedSize) {
            val missing = expectedSize - have
            if (freeSpace(part.parentFile) < missing + MARGIN) throw IOException("Not enough free storage: need ${missing / 1_000_000} MB more.")
        }

        if (expectedSize <= 0 || have < expectedSize) {
            val request = hub.authorized(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            val call = http.newCall(request)
            try {
                call.execute().use { r ->
                    if (r.code == 416) { /* already complete */ }
                    else {
                        if (!r.isSuccessful) throw HuggingFaceException(HuggingFaceClient.describe(r.code), r.code)
                        // A server that ignores Range sends the whole file again; start over rather than corrupt the file.
                        if (have > 0 && r.code != 206) { part.delete(); have = 0 }
                        val total = if (expectedSize > 0) expectedSize else have + (r.body?.contentLength() ?: -1L)
                        emit(DownloadProgress(have, total))
                        RandomAccessFile(part, "rw").use { out ->
                            out.seek(have)
                            val source = r.body!!.source()
                            val buf = ByteArray(64 * 1024)
                            var lastEmit = 0L
                            while (currentCoroutineContext().isActive) {
                                val n = source.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                have += n
                                if (have - lastEmit >= 512 * 1024) { emit(DownloadProgress(have, total)); lastEmit = have }
                            }
                        }
                    }
                }
            } finally {
                call.cancel()
            }
        }

        if (!currentCoroutineContext().isActive) return@flow
        if (expectedSize > 0 && part.length() != expectedSize) throw IOException("The download stopped early (${part.length()} of $expectedSize bytes). Try again to resume.")
        if (sha256 != null && !sha256Of(part).equals(sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("The downloaded file does not match its checksum and was deleted. Try again.")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("Could not move the finished download into place.")
        emit(DownloadProgress(target.length(), target.length()))
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val MARGIN = 256L * 1024 * 1024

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
