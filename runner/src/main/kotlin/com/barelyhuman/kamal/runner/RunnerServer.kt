package com.barelyhuman.kamal.runner

import com.barelyhuman.kamal.agent.AgentJson
import com.barelyhuman.kamal.agent.AlwaysAllow
import com.barelyhuman.kamal.agent.Approval
import com.barelyhuman.kamal.agent.StartRun
import com.barelyhuman.kamal.agent.ArgsResult
import com.barelyhuman.kamal.agent.RemoteToolResult
import com.barelyhuman.kamal.agent.RunCommand
import com.barelyhuman.kamal.agent.ToolException
import com.barelyhuman.kamal.agent.ToolRegistry
import com.barelyhuman.kamal.agent.ToolResult
import com.barelyhuman.kamal.agent.Workspace
import com.barelyhuman.kamal.agent.fileTools
import com.barelyhuman.kamal.agent.toRemoteSpec
import com.barelyhuman.kamal.agent.validateArgs
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A PKCS12 keystore holding the runner's (usually self-signed) certificate and key. */
class TlsConfig(val keystore: File, val password: String)

/**
 * Serves the agent's tools (files and a shell) over HTTP so a phone can work in a real Linux environment.
 *
 *   GET  /v1/health                      no auth; for container health checks
 *   GET  /v1/tools                       tool specs
 *   POST /v1/tools/{name}?workspace=ID   body: JSON arguments; returns {output, isError}
 *   POST /v1/cancel/{callId}             kills a running call (the call id is the X-Call-Id header)
 *
 * Every request except health needs `Authorization: Bearer <token>`. Each workspace id is its own folder under
 * [root], and tools cannot leave it (files) or inherit the runner's environment (commands). Serve it over TLS.
 */
class RunnerServer(
    token: String,
    private val root: File,
    private val host: String = "0.0.0.0",
    private val port: Int = 8080,
    private val tls: TlsConfig? = null,
    models: ModelFactory = ModelFactory.Ollama,
) {
    private val tokenBytes = token.toByteArray()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val calls = ConcurrentHashMap<String, Deferred<ToolResult>>()
    private val registries = ConcurrentHashMap<String, ToolRegistry>()
    private lateinit var server: HttpServer
    private val runs = RunManager(scope, toolsFor = { id -> registryFor(id).all.toList() }, models = models)

    val boundPort: Int get() = server.address.port

    fun start(): RunnerServer {
        root.mkdirs()
        server = if (tls == null) HttpServer.create(InetSocketAddress(host, port), 0) else HttpsServer.create(InetSocketAddress(host, port), 0).also {
            it.httpsConfigurator = HttpsConfigurator(sslContext(tls))
        }
        server.executor = Executors.newCachedThreadPool { r -> Thread(r, "runner-http").apply { isDaemon = true } }
        server.createContext("/v1/") { ex ->
            try {
                route(ex)
            } catch (t: Throwable) {
                runCatching { send(ex, 500, """{"error":"internal error"}""") }
            } finally {
                ex.close()
            }
        }
        server.start()
        return this
    }

    fun stop() {
        runs.stopAll()
        server.stop(0)
        scope.cancel()
        (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
    }

    private fun sslContext(tls: TlsConfig): SSLContext {
        val store = KeyStore.getInstance("PKCS12").apply { FileInputStream(tls.keystore).use { load(it, tls.password.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, tls.password.toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    }

    private fun route(ex: HttpExchange) {
        val path = ex.requestURI.path.removePrefix("/v1/").trim('/')
        val method = ex.requestMethod
        if (method == "GET" && path == "health") return send(ex, 200, """{"ok":true,"version":"$VERSION"}""")
        if (!authorized(ex)) {
            Thread.sleep(250) // blunts guessing
            return send(ex, 401, """{"error":"unauthorized"}""")
        }
        when {
            method == "GET" && path == "tools" ->
                send(ex, 200, AgentJson.encodeToString(registryFor(SPEC_WORKSPACE).all.map { it.toRemoteSpec() }))
            method == "POST" && path.startsWith("tools/") -> callTool(ex, path.removePrefix("tools/"))
            path == "runs" && method == "POST" -> startRun(ex)
            path.startsWith("runs/") -> runRoute(ex, method, path.removePrefix("runs/"))
            method == "POST" && path.startsWith("cancel/") -> {
                calls[path.removePrefix("cancel/")]?.cancel()
                send(ex, 200, """{"ok":true}""")
            }
            else -> send(ex, 404, """{"error":"not found"}""")
        }
    }

    /** POST /v1/runs?workspace=ID starts a run; 409 if one is already going there. */
    private fun startRun(ex: HttpExchange) {
        val workspaceId = query(ex)["workspace"] ?: "default"
        if (!ID.matches(workspaceId)) return send(ex, 400, """{"error":"invalid workspace id"}""")
        val body = ex.requestBody.readNBytes(MAX_RUN_BODY + 1)
        if (body.size > MAX_RUN_BODY) return send(ex, 413, """{"error":"request is too large"}""")
        val request = runCatching { AgentJson.decodeFromString<StartRun>(body.decodeToString()) }.getOrNull()
            ?: return send(ex, 400, """{"error":"bad request"}""")
        if (request.history.isEmpty()) return send(ex, 400, """{"error":"history is empty"}""")
        if (!runs.start(workspaceId, request)) return send(ex, 409, """{"error":"a run is already in progress here"}""")
        send(ex, 200, """{"ok":true}""")
    }

    /** GET /v1/runs/{ws}?from=N, POST /v1/runs/{ws}/approve | stop | always-allow. */
    private fun runRoute(ex: HttpExchange, method: String, rest: String) {
        val workspaceId = rest.substringBefore('/')
        if (!ID.matches(workspaceId)) return send(ex, 400, """{"error":"invalid workspace id"}""")
        val action = rest.substringAfter('/', "")
        when {
            method == "GET" && action.isEmpty() -> {
                val snap = runs.snapshot(workspaceId, query(ex)["from"]?.toIntOrNull() ?: 0) ?: return send(ex, 404, """{"error":"no run here"}""")
                send(ex, 200, AgentJson.encodeToString(snap))
            }
            method == "POST" && action == "approve" -> {
                val a = runCatching { AgentJson.decodeFromString<Approval>(ex.requestBody.readNBytes(1_000).decodeToString()) }.getOrNull()
                    ?: return send(ex, 400, """{"error":"bad request"}""")
                send(ex, if (runs.approve(workspaceId, a.allow)) 200 else 404, """{"ok":true}""")
            }
            method == "POST" && action == "stop" -> send(ex, if (runs.stop(workspaceId)) 200 else 404, """{"ok":true}""")
            method == "POST" && action == "always-allow" -> {
                val a = runCatching { AgentJson.decodeFromString<AlwaysAllow>(ex.requestBody.readNBytes(1_000).decodeToString()) }.getOrNull()
                    ?: return send(ex, 400, """{"error":"bad request"}""")
                send(ex, if (runs.setAlwaysAllow(workspaceId, a.on)) 200 else 404, """{"ok":true}""")
            }
            else -> send(ex, 404, """{"error":"not found"}""")
        }
    }

    private fun callTool(ex: HttpExchange, name: String) {
        val workspaceId = query(ex)["workspace"] ?: "default"
        if (!ID.matches(workspaceId)) return reply(ex, 400, ToolResult("error: invalid workspace id", true))
        val tool = registryFor(workspaceId)[name] ?: return reply(ex, 404, ToolResult("error: unknown tool '$name'", true))

        val body = ex.requestBody.readNBytes(MAX_BODY + 1)
        if (body.size > MAX_BODY) return reply(ex, 413, ToolResult("error: request is larger than ${MAX_BODY / 1_000_000} MB", true))
        val raw: JsonElement = runCatching { AgentJson.parseToJsonElement(body.decodeToString()) }.getOrElse { JsonObject(emptyMap()) }
        val checked = validateArgs(tool, raw)
        if (checked is ArgsResult.Invalid) return reply(ex, 200, ToolResult(checked.message, true))
        checked as ArgsResult.Ok

        val deferred = scope.async {
            try {
                tool.execute(checked.args)
            } catch (e: ToolException) {
                ToolResult(e.message ?: "error", true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult("error: ${tool.name} failed: ${e.message ?: e::class.simpleName}", true)
            }
        }
        val callId = ex.requestHeaders.getFirst("X-Call-Id")
        if (callId != null) calls[callId] = deferred
        try {
            val result = try {
                runBlocking { deferred.await() }
            } catch (e: CancellationException) {
                ToolResult("error: cancelled", true)
            }
            reply(ex, 200, result)
        } finally {
            if (callId != null) calls.remove(callId)
        }
    }

    private fun registryFor(id: String): ToolRegistry = registries.computeIfAbsent(id) {
        // Keeping the workspace object per id keeps "read before edit" state across calls.
        val ws = Workspace(File(root, id).also { if (id != SPEC_WORKSPACE) it.mkdirs() })
        ToolRegistry(fileTools(ws) + RunCommand(ws))
    }

    private fun authorized(ex: HttpExchange): Boolean {
        val header = ex.requestHeaders.getFirst("Authorization") ?: return false
        if (!header.startsWith("Bearer ")) return false
        return MessageDigest.isEqual(header.removePrefix("Bearer ").toByteArray(), tokenBytes) // constant time
    }

    private fun query(ex: HttpExchange): Map<String, String> =
        ex.requestURI.rawQuery.orEmpty().split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }

    private fun reply(ex: HttpExchange, code: Int, result: ToolResult) =
        send(ex, code, AgentJson.encodeToString(RemoteToolResult(result.output, result.isError)))

    private fun send(ex: HttpExchange, code: Int, json: String) {
        val bytes = json.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private companion object {
        val ID = Regex("[A-Za-z0-9-]{1,64}")
        const val SPEC_WORKSPACE = "_spec"
        const val MAX_BODY = 5_000_000
        const val MAX_RUN_BODY = 20_000_000 // a run starts with the whole transcript
        /** 2 = can host agent runs (/v1/runs). */
        const val VERSION = "2"
    }
}
