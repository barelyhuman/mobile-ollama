package com.barelyhuman.kamal.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The machine could not be reached (or answered nonsense). Worth retrying; the run itself may be fine. */
class RunnerUnreachable(message: String) : IOException(message)

/** The machine answered but refused: wrong token, or an error from the runner. */
class RunnerRefused(message: String, val status: Int) : IOException(message)

sealed interface StartOutcome {
    data object Started : StartOutcome
    /** A run is already going in this workspace (for instance the phone started it, then lost contact). Follow it instead. */
    data object AlreadyRunning : StartOutcome
}

/**
 * Starts, follows and controls agent runs that live on a runner. Unlike [RemoteToolbox] (one tool call at a time,
 * with the loop on the phone), the loop here is on the machine, so closing the app does not end the run.
 */
open class RemoteRuns(
    baseUrl: String,
    private val token: String,
    certSha256: String? = null,
    http: OkHttpClient = OllamaModelClient.defaultHttpClient,
) {
    private val baseUrl = baseUrl.trimEnd('/').toHttpUrl()
    private val http = (certSha256?.let { PinnedTls.client(http, it) } ?: http).newBuilder()
        .callTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    /** The runner's protocol version; 1 (or lower) means it cannot host runs and the phone should run the loop itself. */
    open suspend fun version(): Int {
        val text = send(Request.Builder().url(url("v1/health")).build()).use { it.body?.string().orEmpty() }
        return runCatching { AgentJson.parseToJsonElement(text).let { (it as kotlinx.serialization.json.JsonObject)["version"] } }
            .getOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() } ?: 1
    }

    suspend fun start(workspace: String, run: StartRun): StartOutcome {
        val req = auth(Request.Builder().url(url("v1/runs", workspace)).post(AgentJson.encodeToString(run).toRequestBody(JSON))).build()
        return send(req, allow409 = true).use { resp ->
            if (resp.code == 409) StartOutcome.AlreadyRunning else StartOutcome.Started
        }
    }

    /** The run's state with the transcript from message [from] on, or null if the runner has no run for this workspace. */
    suspend fun poll(workspace: String, from: Int): RunSnapshot? {
        val req = auth(Request.Builder().url(url("v1/runs/$workspace", workspace = null, from = from))).build()
        return send(req, allow404 = true).use { resp ->
            if (resp.code == 404) return@use null
            val text = resp.body?.string().orEmpty()
            runCatching { AgentJson.decodeFromString<RunSnapshot>(text) }.getOrElse { throw RunnerUnreachable("the machine sent something that is not a kamal runner reply") }
        }
    }

    suspend fun approve(workspace: String, allow: Boolean) = post("v1/runs/$workspace/approve", AgentJson.encodeToString(Approval(allow)))
    suspend fun stop(workspace: String) = post("v1/runs/$workspace/stop", "{}")
    suspend fun setAlwaysAllow(workspace: String, on: Boolean) = post("v1/runs/$workspace/always-allow", AgentJson.encodeToString(AlwaysAllow(on)))

    private suspend fun post(path: String, body: String) {
        send(auth(Request.Builder().url(url(path)).post(body.toRequestBody(JSON))).build(), allow404 = true).close()
    }

    private fun url(path: String, workspace: String? = null, from: Int? = null) = baseUrl.newBuilder().addPathSegments(path).apply {
        workspace?.let { addQueryParameter("workspace", it) }
        from?.let { addQueryParameter("from", it.toString()) }
    }.build()

    private fun auth(b: Request.Builder) = b.header("Authorization", "Bearer $token")

    private suspend fun send(req: Request, allow404: Boolean = false, allow409: Boolean = false): Response = withContext(Dispatchers.IO) {
        val resp = try {
            await(http.newCall(req))
        } catch (e: IOException) {
            throw RunnerUnreachable("could not reach the machine (${e.message ?: e::class.simpleName})")
        }
        when {
            resp.isSuccessful -> resp
            resp.code == 404 && allow404 -> resp
            resp.code == 409 && allow409 -> resp
            else -> {
                val code = resp.code
                resp.close()
                throw if (code == 401) RunnerRefused("the machine rejected the access token", code) else RunnerRefused("the machine answered HTTP $code", code)
            }
        }
    }

    private suspend fun await(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { if (cont.isActive) cont.resume(response) else response.close() }
        })
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
