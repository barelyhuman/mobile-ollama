package com.barelyhuman.mobileollama.runner

import com.barelyhuman.mobileollama.agent.ArgsResult
import com.barelyhuman.mobileollama.agent.RemoteToolbox
import com.barelyhuman.mobileollama.agent.Tool
import com.barelyhuman.mobileollama.agent.ToolException
import com.barelyhuman.mobileollama.agent.ToolResult
import com.barelyhuman.mobileollama.agent.validateArgs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RunnerServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val token = "t0ken-".repeat(8)
    private lateinit var server: RunnerServer
    private lateinit var root: File
    private val http = OkHttpClient()

    @Before fun setUp() {
        root = tmp.newFolder("root")
        server = RunnerServer(token, root, host = "127.0.0.1", port = 0).start()
    }

    @After fun tearDown() = server.stop()

    private val url get() = "http://127.0.0.1:${server.boundPort}"
    private fun toolbox(workspace: String = "ws1", tok: String = token, base: String = url) = RemoteToolbox(base, tok, workspace)

    private suspend fun Map<String, Tool>.call(name: String, vararg args: Pair<String, Any>): ToolResult {
        val tool = getValue(name)
        val raw = buildJsonObject { args.forEach { (k, v) -> when (v) { is Int -> put(k, v); is Boolean -> put(k, v); else -> put(k, v.toString()) } } }
        val ok = validateArgs(tool, raw) as ArgsResult.Ok
        return tool.execute(ok.args)
    }

    private fun tools(workspace: String = "ws1") = runBlocking { toolbox(workspace).tools().associateBy { it.name } }

    private fun raw(method: String, path: String, auth: String? = "Bearer $token", body: String? = null): Pair<Int, String> {
        val b = Request.Builder().url(url + path)
        if (auth != null) b.header("Authorization", auth)
        b.method(method, body?.toRequestBody("application/json".toMediaType()) ?: if (method == "POST") "".toRequestBody() else null)
        http.newCall(b.build()).execute().use { return it.code to it.body!!.string() }
    }

    private fun running(marker: String) = ProcessHandle.allProcesses().anyMatch { it.info().commandLine().orElse("").contains(marker) }

    @Test fun `health needs no token but everything else does`() {
        assertEquals(200, raw("GET", "/v1/health", auth = null).first)
        assertEquals(401, raw("GET", "/v1/tools", auth = null).first)
        assertEquals(401, raw("GET", "/v1/tools", auth = "Bearer wrong").first)
        assertEquals(401, raw("GET", "/v1/tools", auth = "Basic $token").first)
        assertEquals(401, raw("POST", "/v1/tools/run_command?workspace=ws1", auth = null, body = """{"command":"touch pwned"}""").first)
        assertFalse(File(root, "ws1/pwned").exists())
    }

    @Test fun `a wrong token is reported clearly`() = runBlocking {
        try { toolbox(tok = "x".repeat(40)).tools(); fail() } catch (e: ToolException) {
            assertTrue(e.message, e.message!!.contains("rejected the access token"))
        }
    }

    @Test fun `lists file tools and a shell with the right approval flags`() {
        val t = tools()
        assertEquals(setOf("read_file", "list_dir", "grep", "write_file", "edit_file", "run_command"), t.keys)
        assertTrue(t.getValue("read_file").readOnly)
        assertFalse(t.getValue("write_file").readOnly)
        assertFalse(t.getValue("run_command").readOnly)
        assertEquals("run_command(command: string, timeout_seconds?: integer)", t.getValue("run_command").signature())
    }

    @Test fun `check counts tools`() = runBlocking { assertEquals(6, toolbox().check()) }

    @Test fun `files written remotely land in that workspace folder`() = runBlocking {
        val t = tools()
        assertFalse(t.call("write_file", "path" to "a/b.txt", "content" to "hello").isError)
        assertEquals("hello", File(root, "ws1/a/b.txt").readText())
        assertTrue(t.call("read_file", "path" to "a/b.txt").output.contains("hello"))
        assertEquals("a/", t.call("list_dir").output)
    }

    @Test fun `read-before-edit is enforced across calls`() = runBlocking {
        val t = tools()
        File(root, "ws1").mkdirs(); File(root, "ws1/f.txt").writeText("one")
        assertTrue(t.call("edit_file", "path" to "f.txt", "old_string" to "one", "new_string" to "two").output.contains("read_file"))
        t.call("read_file", "path" to "f.txt")
        assertFalse(t.call("edit_file", "path" to "f.txt", "old_string" to "one", "new_string" to "two").isError)
        assertEquals("two", File(root, "ws1/f.txt").readText())
    }

    @Test fun `commands run in the workspace and workspaces are isolated`() = runBlocking {
        tools("a").call("write_file", "path" to "mine.txt", "content" to "x")
        assertEquals("${File(root, "b").canonicalPath}\n[exit code 0]", tools("b").call("run_command", "command" to "pwd").output)
        assertEquals("(empty directory)", tools("b").call("list_dir").output)
        assertTrue(tools("b").call("read_file", "path" to "../a/mine.txt").output.contains("outside the workspace"))
    }

    @Test fun `bad workspace ids and unknown tools are rejected`() {
        assertEquals(400, raw("POST", "/v1/tools/read_file?workspace=..", body = """{"path":"x"}""").first)
        assertEquals(400, raw("POST", "/v1/tools/read_file?workspace=a%2Fb", body = """{"path":"x"}""").first)
        assertEquals(404, raw("POST", "/v1/tools/format_disk?workspace=ws1", body = "{}").first)
        assertFalse(File(root, "..").resolve("x").exists())
    }

    @Test fun `invalid arguments come back as a tool error the model can read`() = runBlocking {
        val r = raw("POST", "/v1/tools/read_file?workspace=ws1", body = "{}")
        assertEquals(200, r.first)
        assertTrue(r.second, r.second.contains("missing 'path'"))
    }

    @Test fun `the access token is not visible to commands`() = runBlocking {
        val out = tools().call("run_command", "command" to "env; ps aux 2>/dev/null | head -50").output
        assertFalse(out.contains(token))
        assertFalse(out.contains("RUNNER_TOKEN"))
    }

    @Test fun `stopping a call kills the remote process`() = runBlocking {
        val t = tools()
        val job = launch(Dispatchers.Default) { t.call("run_command", "command" to "sleep 26") }
        delay(1_000)
        assertTrue(running("sleep 26"))
        job.cancelAndJoin()
        delay(1_000)
        assertFalse("remote process survived the cancel", running("sleep 26"))
    }

    @Test fun `oversized requests are refused`() = runBlocking {
        val r = tools().call("write_file", "path" to "big.txt", "content" to "x".repeat(5_100_000))
        assertTrue(r.output, r.isError)
        assertFalse(File(root, "ws1/big.txt").exists())
    }

    @Test fun `parallel calls work`() = runBlocking {
        val t = tools()
        File(root, "ws1").mkdirs(); File(root, "ws1/f.txt").writeText("data")
        val results = (1..8).map { async(Dispatchers.Default) { t.call("read_file", "path" to "f.txt") } }.awaitAll()
        assertTrue(results.all { !it.isError && it.output.contains("data") })
    }

    @Test fun `an unreachable runner is a readable error`() = runBlocking {
        val dead = toolbox(base = "http://127.0.0.1:1")
        try { dead.tools(); fail() } catch (e: ToolException) { assertTrue(e.message, e.message!!.contains("unreachable")) }
    }

    @Test fun `something that is not a runner is recognised`() = runBlocking {
        val other = okhttp3.mockwebserver.MockWebServer().apply { enqueue(okhttp3.mockwebserver.MockResponse().setBody("<html>hi</html>")); start() }
        try {
            RemoteToolbox(other.url("/").toString(), token, "ws1").tools(); fail()
        } catch (e: ToolException) {
            assertTrue(e.message, e.message!!.contains("does not look like"))
        } finally { other.shutdown() }
    }

    // --- HTTPS with a pinned self-signed certificate ---

    private class Tls(val server: RunnerServer, val fingerprint: String)

    private fun httpsServer(): Tls {
        val keystore = File(tmp.root, "runner.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val made = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "r", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=runner",
            "-ext", "san=ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12", "-keystore", keystore.path,
            "-storepass", "changeit", "-keypass", "changeit",
        ).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        assertEquals(0, made)
        val store = java.security.KeyStore.getInstance("PKCS12").apply { keystore.inputStream().use { load(it, "changeit".toCharArray()) } }
        val fingerprint = com.barelyhuman.mobileollama.agent.PinnedTls.fingerprint(store.getCertificate("r") as java.security.cert.X509Certificate)
        val s = RunnerServer(token, tmp.newFolder("tls-root"), host = "127.0.0.1", port = 0, tls = TlsConfig(keystore, "changeit")).start()
        return Tls(s, fingerprint)
    }

    @Test fun `https works when the certificate matches the pinned fingerprint`() = runBlocking {
        val tls = httpsServer()
        try {
            val box = RemoteToolbox("https://127.0.0.1:${tls.server.boundPort}", token, "ws1", certSha256 = tls.fingerprint)
            assertEquals(6, box.check())
            val t = box.tools().associateBy { it.name }
            assertEquals("hi\n[exit code 0]", t.call("run_command", "command" to "echo hi").output)
        } finally { tls.server.stop() }
    }

    @Test fun `a fingerprint with colons and uppercase is accepted`() = runBlocking {
        val tls = httpsServer()
        try {
            val colon = tls.fingerprint.uppercase().chunked(2).joinToString(":")
            assertEquals(6, RemoteToolbox("https://127.0.0.1:${tls.server.boundPort}", token, "ws1", certSha256 = colon).check())
        } finally { tls.server.stop() }
    }

    @Test fun `https with a different pinned fingerprint is refused`() = runBlocking {
        val tls = httpsServer()
        try {
            val box = RemoteToolbox("https://127.0.0.1:${tls.server.boundPort}", token, "ws1", certSha256 = "ab".repeat(32))
            try { box.tools(); fail("accepted the wrong certificate") } catch (e: ToolException) {
                assertTrue(e.message, e.message!!.contains("unreachable"))
            }
        } finally { tls.server.stop() }
    }

    @Test fun `https without a pin is refused for a self-signed certificate`() = runBlocking {
        val tls = httpsServer()
        try {
            try { RemoteToolbox("https://127.0.0.1:${tls.server.boundPort}", token, "ws1").tools(); fail("trusted a self-signed certificate") } catch (e: ToolException) {
                assertTrue(e.message, e.message!!.contains("unreachable"))
            }
        } finally { tls.server.stop() }
    }

    @Test fun `a malformed fingerprint is rejected up front`() {
        try { RemoteToolbox(url, token, "ws1", certSha256 = "not-a-fingerprint"); fail() } catch (_: IllegalArgumentException) {}
    }
}

