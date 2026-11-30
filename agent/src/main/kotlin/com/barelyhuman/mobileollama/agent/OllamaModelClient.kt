package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

class OllamaException(message: String, val status: Int? = null) : IOException(message)

/**
 * [capabilities] comes from /api/tags (for example completion, tools, thinking, vision). The agent needs tool calling,
 * but an empty list means the server did not say (older or self-hosted Ollama), which is not the same as "no tools".
 */
@Serializable
data class ModelInfo(val name: String, val size: Long? = null, val capabilities: List<String> = emptyList()) {
    val supportsTools: Boolean get() = capabilities.isEmpty() || "tools" in capabilities
}

@Serializable
private data class TagsResponse(val models: List<ModelInfo> = emptyList())

@Serializable
private data class ChunkDto(
    val message: Message? = null,
    val done: Boolean = false,
    val error: String? = null,
    @SerialName("prompt_eval_count") val promptEvalCount: Int? = null,
    @SerialName("eval_count") val evalCount: Int? = null,
)

@Serializable
private data class ErrorBody(val error: String? = null)

data class ModelOptions(
    /** Self-hosted Ollama silently truncates from the front at its default window; always set this. */
    val numCtx: Int? = 16384,
    val temperature: Double? = 0.2,
    val seed: Int? = null,
)

/** Talks to any Ollama server: local, remote, or Ollama Cloud (https://ollama.com). */
class OllamaModelClient(
    baseUrl: String,
    private val model: String,
    private val apiKey: String? = null,
    private val options: ModelOptions = ModelOptions(),
    private val http: OkHttpClient = defaultHttpClient,
    /** Retries for transient failures before any output has streamed (5xx, 429, connect errors). */
    private val maxRetries: Int = 4,
    private val retryDelayMs: Long = 1_000,
) : ModelClient {
    private val baseUrl: HttpUrl = baseUrl.trimEnd('/').toHttpUrl()

    override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, onText: (String) -> Unit): ModelReply =
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("model", model)
                put("stream", true)
                put("messages", AgentJson.encodeToJsonElement(messages))
                if (tools.isNotEmpty()) put("tools", JsonArray(tools))
                putJsonObject("options") {
                    options.numCtx?.let { put("num_ctx", it) }
                    options.temperature?.let { put("temperature", it) }
                    options.seed?.let { put("seed", it) }
                }
            }
            val payload = body.toString().toRequestBody(jsonMediaType)
            val current = AtomicReference<Call?>()
            // Reads block on the socket; cancelling the call is what makes coroutine cancellation prompt.
            val onCancel = coroutineContext.job.invokeOnCompletion { current.get()?.cancel() }
            try {
                val content = StringBuilder()
                val calls = mutableListOf<ToolCall>()
                var prompt: Int? = null
                var completion: Int? = null
                connect(current) { http.newCall(request("api/chat").post(payload).build()) }.use { resp ->
                    val source = resp.body!!.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val chunk = AgentJson.decodeFromString<ChunkDto>(line)
                        chunk.error?.let { throw OllamaException(it) }
                        chunk.message?.let { m ->
                            if (m.content.isNotEmpty()) { content.append(m.content); onText(m.content) }
                            m.toolCalls?.let(calls::addAll)
                        }
                        if (chunk.done) {
                            prompt = chunk.promptEvalCount
                            completion = chunk.evalCount
                            break
                        }
                    }
                }
                ModelReply(Message.assistant(content.toString(), calls.ifEmpty { null }), prompt, completion)
            } finally {
                onCancel.dispose()
                current.get()?.cancel()
            }
        }

    /** Opens the response, retrying transient failures. Never retries once a response has started streaming. */
    private suspend fun connect(current: AtomicReference<Call?>, newCall: () -> Call): Response {
        var attempt = 0
        while (true) {
            val call = newCall().also { current.set(it) }
            try {
                return ok(call.execute())
            } catch (e: IOException) {
                val transient = if (e is OllamaException) e.status in RETRYABLE_STATUS else true
                if (!currentCoroutineContext().isActive || !transient || attempt >= maxRetries) throw e
            }
            delay(retryDelayMs shl attempt) // exponential: 1s, 2s, 4s, 8s
            attempt++
        }
    }

    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        ok(http.newCall(request("api/tags").get().build()).execute()).use { resp ->
            AgentJson.decodeFromString<TagsResponse>(resp.body!!.string()).models
        }
    }

    private fun request(path: String): Request.Builder {
        val builder = Request.Builder().url(baseUrl.newBuilder().addPathSegments(path).build())
        apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    private fun ok(resp: Response): Response {
        if (resp.isSuccessful) return resp
        val raw = resp.use { it.body?.string().orEmpty() }
        val detail = runCatching { AgentJson.decodeFromString<ErrorBody>(raw).error }.getOrNull()
            ?: raw.ifBlank { resp.message }
        val hint = if (resp.code == 401) " (missing or invalid API key)" else ""
        throw OllamaException("HTTP ${resp.code}: $detail$hint", resp.code)
    }

    companion object {
        private val jsonMediaType = "application/json".toMediaType()
        private val RETRYABLE_STATUS = setOf(429, 500, 502, 503, 504)

        // Generous read timeout: large models can take a while before the first token.
        val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }
}
