package com.barelyhuman.kamal.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class WebSearchHit(
    val title: String = "",
    val url: String = "",
    val content: String = "",
)

@Serializable
data class WebSearchResponse(val results: List<WebSearchHit> = emptyList())

@Serializable
data class WebFetchResponse(
    val title: String = "",
    val content: String = "",
    val links: List<String> = emptyList(),
)

@Serializable
private data class WebErrorBody(val error: String? = null)

/** Talks only to ollama.com for web search/fetch. The API key is never sent to URLs the model names. */
interface OllamaWeb {
    suspend fun search(query: String, maxResults: Int): WebSearchResponse
    suspend fun fetch(url: String): WebFetchResponse
}

class HttpOllamaWeb(
    private val apiKey: () -> String?,
    private val http: OkHttpClient = defaultHttp,
    /** Tests point this at a MockWebServer; production always uses https://ollama.com. */
    private val apiBase: HttpUrl = OLLAMA_COM,
) : OllamaWeb {
    override suspend fun search(query: String, maxResults: Int): WebSearchResponse = withContext(Dispatchers.IO) {
        post("api/web_search", buildJsonObject {
            put("query", query)
            put("max_results", maxResults)
        }, WebSearchResponse.serializer())
    }

    override suspend fun fetch(url: String): WebFetchResponse = withContext(Dispatchers.IO) {
        post("api/web_fetch", buildJsonObject { put("url", url) }, WebFetchResponse.serializer())
    }

    private suspend fun <T> post(path: String, body: kotlinx.serialization.json.JsonObject, serializer: kotlinx.serialization.KSerializer<T>): T {
        val key = apiKey()?.takeIf { it.isNotBlank() }
            ?: throw ToolException("error: web access needs an Ollama API key (add it in Settings for Ollama Cloud)")
        val payload = body.toString().toRequestBody(JSON)
        val req = Request.Builder()
            .url(apiBase.newBuilder().addPathSegments(path).build())
            .header("Authorization", "Bearer $key")
            .post(payload)
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    return AgentJson.decodeFromString(serializer, resp.body!!.string())
                }
                val raw = resp.body?.string().orEmpty()
                val detail = runCatching { AgentJson.decodeFromString<WebErrorBody>(raw).error }.getOrNull()
                    ?: raw.ifBlank { resp.message }
                when (resp.code) {
                    401 -> throw ToolException("error: web access rejected the API key (check Settings)")
                    429 -> throw ToolException("error: web search rate limit reached; continue without search or try again later")
                    in 500..599 -> throw ToolException("error: web service unavailable (HTTP ${resp.code}); continue without search")
                    else -> throw ToolException("error: web request failed (HTTP ${resp.code}): $detail")
                }
            }
        } catch (e: ToolException) {
            throw e
        } catch (e: IOException) {
            throw ToolException("error: could not reach ollama.com for web access (${e.message ?: "offline"}); continue without search")
        }
    }

    companion object {
        val OLLAMA_COM: HttpUrl = "https://ollama.com".toHttpUrl()
        private val JSON = "application/json".toMediaType()
        val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    }
}

/** Fixed responses for tests and scripted evals (no network). */
class FakeOllamaWeb(
    private val onSearch: (query: String, maxResults: Int) -> WebSearchResponse = { _, _ -> WebSearchResponse(emptyList()) },
    private val onFetch: (url: String) -> WebFetchResponse = { WebFetchResponse() },
) : OllamaWeb {
    override suspend fun search(query: String, maxResults: Int) = onSearch(query, maxResults)
    override suspend fun fetch(url: String) = onFetch(url)
}