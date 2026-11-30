package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class RemoteParam(val name: String, val type: String, val description: String, val required: Boolean = true)

@Serializable
data class RemoteToolSpec(val name: String, val description: String, val readOnly: Boolean, val params: List<RemoteParam>)

@Serializable
data class RemoteToolResult(val output: String, val isError: Boolean = false)

fun Tool.toRemoteSpec() = RemoteToolSpec(name, description, readOnly, params.map { RemoteParam(it.name, it.type.json, it.description, it.required) })

/**
 * Client for a remote runner. The runner lists its own tools, so new tools there show up in the app
 * without an app update. Each tool call runs in the workspace folder named [workspaceId].
 */
class RemoteToolbox(
    baseUrl: String,
    private val token: String,
    private val workspaceId: String,
    /** SHA-256 of the runner's self-signed certificate, set up over SSH. Null for plain http or a normally trusted https server. */
    certSha256: String? = null,
    http: OkHttpClient = OllamaModelClient.defaultHttpClient,
) {
    private val baseUrl = baseUrl.trimEnd('/').toHttpUrl()
    // A command can run for up to ten minutes, so the read timeout must outlast it.
    private val http = (certSha256?.let { PinnedTls.client(http, it) } ?: http).newBuilder().readTimeout(11, TimeUnit.MINUTES).build()

    /** Checks that the runner is reachable and the token is accepted. Returns how many tools it offers. */
    suspend fun check(): Int {
        get("v1/health") // reachable (no token needed)
        return tools().size
    }

    suspend fun tools(): List<Tool> {
        val text = get("v1/tools")
        val specs = runCatching { AgentJson.decodeFromString<List<RemoteToolSpec>>(text) }
            .getOrElse { throw ToolException("error: that address does not look like a mobile-ollama runner") }
        return specs.map { RemoteTool(it) }
    }

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(baseUrl.newBuilder().addPathSegments(path).build()).header("Authorization", "Bearer $token").build()
        try {
            await(http.newCall(req)).use { resp ->
                val text = body(resp)
                if (!resp.isSuccessful) throw ToolException("error: the remote workspace returned HTTP ${resp.code}")
                text
            }
        } catch (e: IOException) {
            throw ToolException("error: the remote workspace is unreachable (${e.message ?: e::class.simpleName})")
        }
    }

    private fun body(resp: Response): String {
        if (resp.code == 401) throw ToolException("error: the remote workspace rejected the access token")
        return resp.body?.string().orEmpty()
    }

    private inner class RemoteTool(private val spec: RemoteToolSpec) : Tool {
        override val name = spec.name
        override val description = spec.description
        override val readOnly = spec.readOnly
        override val params = spec.params.map { p ->
            Param(p.name, ParamType.values().firstOrNull { it.json == p.type } ?: ParamType.STRING, p.description, p.required)
        }

        override suspend fun execute(args: Args): ToolResult {
            val payload = buildJsonObject {
                for ((k, v) in args.toMap()) when (v) {
                    is Int -> put(k, v)
                    is Boolean -> put(k, v)
                    else -> put(k, v.toString())
                }
            }
            val callId = UUID.randomUUID().toString()
            val url = baseUrl.newBuilder().addPathSegments("v1/tools/$name").addQueryParameter("workspace", workspaceId).build()
            val req = Request.Builder().url(url).header("Authorization", "Bearer $token").header("X-Call-Id", callId)
                .post(payload.toString().toRequestBody(JSON)).build()
            return withContext(Dispatchers.IO) {
                try {
                    await(http.newCall(req), onCancel = { cancelRemote(callId) }).use { resp ->
                        // The runner answers tool problems (including 4xx such as "too large") with a structured body the model can read.
                        val result = runCatching { AgentJson.decodeFromString<RemoteToolResult>(body(resp)) }
                            .getOrElse { if (it is ToolException) throw it else throw ToolException("error: the remote workspace returned HTTP ${resp.code}") }
                        ToolResult(result.output, result.isError)
                    }
                } catch (e: IOException) {
                    throw ToolException("error: the remote workspace is unreachable (${e.message ?: e::class.simpleName})")
                }
            }
        }
    }

    /** Best effort: tells the runner to kill a command the user stopped. */
    private fun cancelRemote(callId: String) {
        val req = Request.Builder().url(baseUrl.newBuilder().addPathSegments("v1/cancel/$callId").build())
            .header("Authorization", "Bearer $token").post("".toRequestBody(JSON)).build()
        http.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    private suspend fun await(call: Call, onCancel: () -> Unit = {}): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel(); onCancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
