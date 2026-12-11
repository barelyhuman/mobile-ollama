package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.agent.AgentJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * boxd's public API is gRPC (`boxd.api.v1.BoxdApi`), which it also serves as grpc-web on the same port, so a
 * plain HTTP client can use it. An API key is exchanged for a one-hour JWT, refreshed before it runs out.
 * The few messages used are encoded by hand (see [Proto]) rather than pulling in protobuf code generation.
 *
 * Unverified against a live account: the `Exec` call is a bidirectional stream in the proto and is sent here
 * as a single request frame with the reply streamed back, which grpc-web allows. See docs/REMOTE.md.
 */
class BoxdGrpcWebClient(
    private val apiKey: String,
    /** The endpoint of the region this client works in: machine calls go here. See [BoxdRegion.apiUrl]. */
    private val apiUrl: String = BoxdRegion.FRANKFURT.apiUrl,
    private val authUrl: String = "https://app.boxd.sh",
    http: OkHttpClient = OkHttpClient(),
    private val nowSecs: () -> Long = { System.currentTimeMillis() / 1000 },
    /** Account, org and region calls always go to the home region, whichever region machines are in. */
    private val homeUrl: String = BoxdRegion.FRANKFURT.apiUrl.takeIf { apiUrl == BoxdRegion.FRANKFURT.apiUrl || apiUrl == BoxdRegion.NEW_YORK.apiUrl } ?: apiUrl,
    /**
     * Exec runs the agent's commands, which may take up to 10 minutes (the run_command limit) plus startup and
     * output transfer; every other call stays at 150 s.
     */
    execTimeoutMs: Long = 12 * 60_000L,
) : BoxdApi {
    private val http = http.newBuilder().callTimeout(150, TimeUnit.SECONDS).build()
    private val execHttp = http.newBuilder().callTimeout(execTimeoutMs, TimeUnit.MILLISECONDS).readTimeout(execTimeoutMs, TimeUnit.MILLISECONDS).build()
    private val lock = Mutex()
    private var jwt: String? = null
    private var jwtExpires = 0L

    override suspend fun whoami(): String = Proto.fields(call("Whoami", ByteArray(0), home = true).first()).str(1)

    override suspend fun regions(): List<BoxdRegion> {
        val reply = call("ListRegions", ByteArray(0), home = true).first()
        return Proto.fields(reply).all(1).map { r ->
            val f = Proto.fields(r)
            val state = f.str(9).ifEmpty { "enabled" }
            BoxdRegion(f.str(1), f.str(2), endpointUrl(f.str(4)), f.bool(8), state == "enabled", state)
        }.filter { it.id.isNotEmpty() && it.apiUrl.isNotEmpty() }
    }

    private fun endpointUrl(e: String) = if (e.isEmpty() || "://" in e) e else "https://$e"

    override suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine {
        val config = Proto.Writer().varint(1, size.vcpu.toLong()).varint(2, size.memoryGib * GIB).bytes()
        val req = Proto.Writer().string(1, name).message(8, config).apply { deleteAfterSecs?.let { varint(16, it) } }.bytes()
        val f = Proto.fields(call("CreateVm", req).first())
        val inline = f.msg(9)
        // Without the machine in the reply (older server, or the read-back timed out) the server may also have
        // ignored delete_after_secs, so set the lease ourselves: it is the money-safety net.
        if (inline == null && deleteAfterSecs != null) {
            call("SetDeleteAfter", Proto.Writer().string(1, f.str(1)).varint(2, deleteAfterSecs).bytes())
        }
        return inline?.let { machineOf(it) } ?: BoxdMachine(f.str(1), f.str(2), f.str(6), "boxd.sh", size.vcpu, size.memoryGib * GIB)
    }

    override suspend fun machine(id: String): BoxdMachine = machineOf(Proto.fields(call("GetVm", Proto.Writer().string(1, id).bytes()).first()))

    override suspend fun exec(id: String, command: String): BoxdExec {
        val req = Proto.Writer().string(4, command).string(5, id).bytes()
        val out = StringBuilder()
        var exit = 0
        for (frame in call("Exec", req)) {
            val f = Proto.fields(frame)
            out.append(f.bytes(1).toString(Charsets.UTF_8))
            exit = f.int(6)
        }
        return BoxdExec(out.toString(), exit)
    }

    override suspend fun clearDeleteAfter(id: String) { call("SetDeleteAfter", Proto.Writer().string(1, id).bytes()) }

    override suspend fun destroyMachine(id: String) {
        try { call("DestroyVm", Proto.Writer().string(1, id).bytes()) } catch (e: BoxdException) { if (e.code != BoxdStatus.NOT_FOUND) throw e }
    }

    private fun machineOf(f: Proto.Fields) = BoxdMachine(f.str(1), f.str(2), f.str(5), f.str(12).ifEmpty { "boxd.sh" }, f.int(15), f.long(16))

    /** [stale] is a token the server just refused: if another call already replaced it, use the new one. */
    private suspend fun token(stale: String? = null): String = lock.withLock {
        val cached = jwt
        if (cached != null && cached != stale && nowSecs() < jwtExpires - 60) return cached
        val body = buildJsonObject { put("api_key", apiKey) }.toString().toRequestBody(JSON)
        val request = Request.Builder().url("${authUrl.trimEnd('/')}/api/v1/auth/token").post(body).build()
        val text = withContext(Dispatchers.IO) {
            try {
                http.newCall(request).execute().use { resp ->
                    val t = resp.body?.string().orEmpty()
                    when {
                        resp.code == 401 || resp.code == 403 -> throw BoxdException("boxd did not accept that API key. Check that it is current and copied completely.", BoxdStatus.UNAUTHENTICATED)
                        resp.code == 429 -> throw BoxdException("boxd is limiting sign-ins from this network. Wait a minute and try again.", BoxdStatus.RESOURCE_EXHAUSTED)
                        !resp.isSuccessful -> throw BoxdException("boxd answered HTTP ${resp.code} to the key exchange.", BoxdStatus.OTHER)
                    }
                    t
                }
            } catch (e: IOException) { throw unreachable(e) }
        }
        val parsed = AgentJson.decodeFromString<TokenResponse>(text)
        jwt = parsed.token
        jwtExpires = if (parsed.expiresAt > 0) parsed.expiresAt else nowSecs() + 3000
        parsed.token
    }

    /** Sends one request and returns the data frames of the reply; throws [BoxdException] for a non-zero grpc-status. */
    private suspend fun call(method: String, message: ByteArray, staleToken: String? = null, home: Boolean = false): List<ByteArray> {
        val jwt = token(staleToken)
        val body = ByteArrayOutputStream().apply {
            write(0); write(byteArrayOf((message.size ushr 24).toByte(), (message.size ushr 16).toByte(), (message.size ushr 8).toByte(), message.size.toByte())); write(message)
        }.toByteArray()
        val request = Request.Builder().url("${(if (home) homeUrl else apiUrl).trimEnd('/')}/boxd.api.v1.BoxdApi/$method")
            .header("Authorization", "Bearer $jwt").header("x-grpc-web", "1").header("Accept", GRPC_WEB)
            .post(body.toRequestBody(GRPC_WEB.toMediaType())).build()
        val (frames, status, message2) = withContext(Dispatchers.IO) {
            try {
                (if (method == "Exec") execHttp else http).newCall(request).execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    var status = resp.header("grpc-status")?.toIntOrNull()
                    var truncated = false
                    var msg = resp.header("grpc-message")
                    val data = mutableListOf<ByteArray>()
                    var i = 0
                    while (i + 5 <= bytes.size) {
                        val flag = bytes[i].toInt() and 0xff
                        val len = ((bytes[i + 1].toInt() and 0xff) shl 24) or ((bytes[i + 2].toInt() and 0xff) shl 16) or
                            ((bytes[i + 3].toInt() and 0xff) shl 8) or (bytes[i + 4].toInt() and 0xff)
                        if (len < 0 || i + 5 + len > bytes.size) { truncated = true; break }
                        val payload = bytes.copyOfRange(i + 5, i + 5 + len)
                        if (flag and 0x80 != 0) {
                            payload.toString(Charsets.UTF_8).lines().forEach { line ->
                                val k = line.substringBefore(':').trim().lowercase()
                                val v = line.substringAfter(':', "").trim()
                                if (k == "grpc-status") status = v.toIntOrNull() else if (k == "grpc-message") msg = v
                            }
                        } else data += payload
                        i += 5 + len
                    }
                    if (status == null && !resp.isSuccessful) status = if (resp.code == 401) 16 else 2
                    // A reply with no status, or cut short, is not a success: Exec would report exit 0 with partial output.
                    if (status == null || truncated || i != bytes.size) { status = 14; msg = "incomplete reply" }
                    Triple(data, status!!, msg)
                }
            } catch (e: IOException) { throw unreachable(e) }
        }
        if (status == 16 && staleToken == null) return call(method, message, staleToken = jwt, home = home) // the JWT may have just expired
        if (status != 0) throw failure(status, message2)
        return if (method == "Exec" || frames.isNotEmpty()) frames else listOf(ByteArray(0))
    }

    private fun unreachable(e: IOException) = BoxdException("Could not reach boxd (${e.message ?: e::class.simpleName}). Check the connection and try again.", BoxdStatus.UNAVAILABLE)

    private fun failure(status: Int, rawMessage: String?): BoxdException {
        val detail = rawMessage?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }?.takeIf { it.isNotBlank() }
        val code = when (status) {
            16 -> BoxdStatus.UNAUTHENTICATED; 7 -> BoxdStatus.PERMISSION_DENIED; 5 -> BoxdStatus.NOT_FOUND
            8 -> BoxdStatus.RESOURCE_EXHAUSTED; 3 -> BoxdStatus.INVALID_ARGUMENT; 9 -> BoxdStatus.FAILED_PRECONDITION
            10 -> BoxdStatus.ABORTED; 14 -> BoxdStatus.UNAVAILABLE; 13 -> BoxdStatus.INTERNAL; else -> BoxdStatus.OTHER
        }
        val text = when (code) {
            BoxdStatus.UNAUTHENTICATED -> "boxd did not accept that API key. Check that it is current and copied completely."
            BoxdStatus.PERMISSION_DENIED -> "That key is not allowed to do this${detail?.let { " ($it)" } ?: ""}. Use a member key from the console."
            BoxdStatus.RESOURCE_EXHAUSTED -> detail ?: "You have reached your machine limit or quota at boxd."
            BoxdStatus.UNAVAILABLE -> "boxd is unavailable right now. Try again shortly."
            else -> detail ?: "boxd answered with status $status."
        }
        return BoxdException(text, code)
    }

    @Serializable private data class TokenResponse(val token: String, @kotlinx.serialization.SerialName("expires_at") val expiresAt: Long = 0)

    private companion object {
        const val GRPC_WEB = "application/grpc-web+proto"
        const val GIB = 1024L * 1024 * 1024
        val JSON = "application/json".toMediaType()
    }
}

/** Just enough protobuf for the handful of boxd messages used: varints and length-delimited fields. */
internal object Proto {
    class Writer {
        private val out = ByteArrayOutputStream()
        private fun raw(v: Long) { var x = v; while (x and 0x7f.inv().toLong() != 0L) { out.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun varint(field: Int, v: Long) = apply { raw((field shl 3).toLong()); raw(v) }
        fun bytes(field: Int, b: ByteArray) = apply { raw(((field shl 3) or 2).toLong()); raw(b.size.toLong()); out.write(b) }
        fun string(field: Int, s: String) = if (s.isEmpty()) this else bytes(field, s.toByteArray())
        fun message(field: Int, b: ByteArray) = bytes(field, b)
        fun bytes(): ByteArray = out.toByteArray()
    }

    class Fields(private val values: Map<Int, List<Any>>) {
        fun bytes(n: Int): ByteArray = (values[n]?.lastOrNull() as? ByteArray) ?: ByteArray(0)
        fun str(n: Int): String = bytes(n).toString(Charsets.UTF_8)
        fun long(n: Int): Long = (values[n]?.lastOrNull() as? Long) ?: 0L
        fun int(n: Int): Int = long(n).toInt()
        fun all(n: Int): List<ByteArray> = (values[n] ?: emptyList()).filterIsInstance<ByteArray>()
        fun bool(n: Int): Boolean = long(n) != 0L
        fun msg(n: Int): Fields? = (values[n]?.lastOrNull() as? ByteArray)?.let { fields(it) }
    }

    fun fields(b: ByteArray): Fields {
        val map = mutableMapOf<Int, MutableList<Any>>()
        var i = 0
        fun varint(): Long { var r = 0L; var s = 0; while (i < b.size) { val c = b[i++].toInt(); r = r or ((c and 0x7f).toLong() shl s); if (c and 0x80 == 0) return r; s += 7 }; return r }
        while (i < b.size) {
            val tag = varint()
            val n = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> map.getOrPut(n) { mutableListOf() } += varint()
                2 -> { val len = varint().toInt(); if (len < 0 || i + len > b.size) break; map.getOrPut(n) { mutableListOf() } += b.copyOfRange(i, i + len); i += len }
                1 -> i += 8
                5 -> i += 4
                else -> break
            }
        }
        return Fields(map)
    }
}
