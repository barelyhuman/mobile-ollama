package com.barelyhuman.mobileollama.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class OllamaException(message: String, val status: Int? = null) : IOException(message)

/** Talks to any Ollama server: local, remote, or Ollama Cloud (https://ollama.com). */
class OllamaClient(
    baseUrl: String,
    private val apiKey: String? = null,
    private val http: OkHttpClient = defaultHttpClient,
) {
    private val baseUrl: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()

    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        execute(request("api/tags").get().build()).use { resp ->
            json.decodeFromString<TagsResponse>(resp.body!!.string()).models
        }
    }

    /** Streams /api/chat. Emits each chunk; the final one has done = true. */
    fun chat(model: String, messages: List<ChatMessage>): Flow<ChatChunk> = callbackFlow {
        val body = json.encodeToString(ChatRequest.serializer(), ChatRequest(model, messages))
            .toRequestBody(jsonMediaType)
        val call = http.newCall(request("api/chat").post(body).build())
        launch(Dispatchers.IO) {
            try {
                execute(call.execute()).use { resp ->
                    val source = resp.body!!.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val chunk = json.decodeFromString<ChatChunk>(line)
                        chunk.error?.let { throw OllamaException(it) }
                        send(chunk)
                        if (chunk.done) break
                    }
                }
                close()
            } catch (e: Throwable) {
                close(e)
            }
        }
        // The read loop blocks on the socket; cancelling the call is what unblocks it.
        awaitClose { call.cancel() }
    }

    private fun request(path: String): Request.Builder {
        val builder = Request.Builder().url(baseUrl.newBuilder().addPathSegments(path).build())
        apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    private fun execute(request: Request): Response = execute(http.newCall(request).execute())

    private fun execute(resp: Response): Response {
        if (resp.isSuccessful) return resp
        val raw = resp.use { it.body?.string().orEmpty() }
        val detail = runCatching { json.decodeFromString<ErrorBody>(raw).error }.getOrNull()
            ?: raw.ifBlank { resp.message }
        val hint = if (resp.code == 401) " (missing or invalid API key)" else ""
        throw OllamaException("HTTP ${resp.code}: $detail$hint", resp.code)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val jsonMediaType = "application/json".toMediaType()

        // Generous read timeout: large models can take a while before the first token.
        val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }
}
