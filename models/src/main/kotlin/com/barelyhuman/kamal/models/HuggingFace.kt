package com.barelyhuman.kamal.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class HuggingFaceException(message: String, val status: Int? = null) : IOException(message)

/** A model repository on the Hub. */
@Serializable
data class HfModel(
    val id: String,
    val downloads: Long = 0,
    val likes: Long = 0,
    @SerialName("pipeline_tag") val pipelineTag: String? = null,
    val tags: List<String> = emptyList(),
)

/** One file of a repository. [sha256] is the content hash Hugging Face records for large files. */
data class HfFile(val path: String, val sizeBytes: Long, val sha256: String?) {
    val name: String get() = path.substringAfterLast('/')
    val quant: String? get() = quantLabel(name)
    val kind: FileKind get() = fileKind(path)
}

private val QUANT = Regex("""(?i)(?<![A-Za-z0-9])(IQ\d(?:_[A-Z0-9]+)*|TQ\d_\d|Q\d(?:_[A-Z0-9]+)+|MXFP4|F16|BF16|F32)(?![A-Za-z0-9])""")

/** The quantization label in a GGUF file name ("Q4_K_M", "IQ3_XXS", "BF16"), upper case; null when there is none. */
fun quantLabel(fileName: String): String? = QUANT.find(fileName.substringAfterLast('/'))?.value?.uppercase()

@Serializable
private data class TreeEntry(val type: String = "", val path: String = "", val size: Long = 0, val lfs: Lfs? = null) {
    @Serializable
    data class Lfs(val oid: String? = null, val size: Long? = null)
}

/**
 * The part of the Hugging Face Hub API the app needs: find GGUF repositories and list their files.
 * Nothing is cached; every call asks the Hub. The access token is only ever sent to the Hub's own host.
 */
class HuggingFaceClient(
    private val token: () -> String? = { null },
    private val http: OkHttpClient = defaultHttp,
    private val base: HttpUrl = "https://huggingface.co".toHttpUrl(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(query: String, limit: Int = 30): List<HfModel> {
        val url = base.newBuilder().addPathSegments("api/models")
            .addQueryParameter("filter", "gguf")
            .addQueryParameter("sort", "downloads")
            .addQueryParameter("direction", "-1")
            .addQueryParameter("limit", limit.toString())
        if (query.isNotBlank()) url.addQueryParameter("search", query.trim())
        return json.decodeFromString(ListSerializer(HfModel.serializer()), get(url.build()))
    }

    /** The .gguf files of [repoId], smallest first. Projector files for vision models (`mmproj`) are included so the UI can tell them apart. */
    suspend fun ggufFiles(repoId: String): List<HfFile> {
        requireRepoId(repoId)
        val url = base.newBuilder().addPathSegments("api/models/$repoId/tree/main").addQueryParameter("recursive", "true").build()
        return json.decodeFromString(ListSerializer(TreeEntry.serializer()), get(url))
            .filter { it.type == "file" && it.path.endsWith(".gguf", ignoreCase = true) }
            .map { HfFile(it.path, it.lfs?.size ?: it.size, it.lfs?.oid) }
            .sortedBy { it.sizeBytes }
    }

    /** Direct download URL for a file on the main branch. */
    fun downloadUrl(repoId: String, path: String): HttpUrl {
        requireRepoId(repoId)
        return base.newBuilder().addPathSegments("$repoId/resolve/main").apply { path.split('/').forEach { addPathSegment(it) } }.build()
    }

    /** Whether [url] is on the Hub, i.e. whether the token may be sent to it. */
    fun isHubUrl(url: HttpUrl) = url.host == base.host

    fun authorized(url: HttpUrl, builder: Request.Builder = Request.Builder()): Request.Builder {
        builder.url(url)
        token()?.takeIf { it.isNotBlank() && isHubUrl(url) }?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    private suspend fun get(url: HttpUrl): String = withContext(Dispatchers.IO) {
        http.newCall(authorized(url).build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HuggingFaceException(describe(r.code), r.code)
            body
        }
    }

    private fun requireRepoId(id: String) =
        require(REPO.matches(id)) { "invalid repository id: $id" }

    companion object {
        private val REPO = Regex("""[A-Za-z0-9][\w.\-]*/[\w.\-]+""")

        fun describe(status: Int) = when (status) {
            401 -> "Hugging Face asked for a login (HTTP 401). Add an access token in Settings."
            403 -> "This model is gated or private (HTTP 403). Accept its terms on huggingface.co and add an access token in Settings."
            404 -> "Not found on Hugging Face (HTTP 404)."
            429 -> "Hugging Face is rate limiting requests (HTTP 429). Try again in a minute."
            else -> "Hugging Face returned HTTP $status."
        }

        val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
