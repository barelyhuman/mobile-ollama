package com.barelyhuman.kamal.bootstrap.boxd

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BoxdGrpcWebClientTest {
    private val server = MockWebServer().apply { start() }
    private var now = 1_000L
    private val base = server.url("/").toString()
    private fun client() = BoxdGrpcWebClient("bxd_secret", base, base, nowSecs = { now })
    @After fun stop() = server.shutdown()

    private fun frame(flag: Int, p: ByteArray) = Buffer().writeByte(flag).writeInt(p.size).write(p)
    private fun ok(vararg msgs: ByteArray): MockResponse {
        val b = Buffer()
        msgs.forEach { b.write(frame(0, it), it.size + 5L) }
        b.write(frame(0x80, "grpc-status: 0\r\n".toByteArray()), 5L + 16)
        return MockResponse().setBody(b).setHeader("content-type", "application/grpc-web+proto")
    }
    private fun token(exp: Long = 5_000) = MockResponse().setBody("""{"token":"jwt1","expires_at":$exp,"user_id":"u"}""")

    @Test fun whoamiExchangesKeyThenSendsBearerJwtWithFraming() = runBlocking {
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().string(1, "usr_9").bytes()))
        assertEquals("usr_9", client().whoami())
        assertTrue(server.takeRequest().body.readUtf8().contains("bxd_secret"))
        val r = server.takeRequest()
        assertEquals("/boxd.api.v1.BoxdApi/Whoami", r.path)
        assertEquals("Bearer jwt1", r.getHeader("Authorization"))
        assertEquals("application/grpc-web+proto", r.getHeader("Content-Type"))
        assertEquals(5L, r.body.size)
    }

    @Test fun createEncodesNameConfigAndLeaseAndReadsInlineMachine() = runBlocking {
        val machine = Proto.Writer().string(1, "vm_7").string(2, "box").string(5, "running").string(12, "boxd.sh").varint(15, 2).bytes()
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().string(1, "vm_7").message(9, machine).bytes()))
        val m = client().createMachine("box", BoxdSize(2, 8), 1800)
        assertEquals("vm_7", m.id); assertTrue(m.running); assertEquals("https://box.boxd.sh", m.httpsUrl)
        server.takeRequest()
        val sent = server.takeRequest().body.readByteArray().let { Proto.fields(it.copyOfRange(5, it.size)) }
        assertEquals("box", sent.str(1)); assertEquals(1800L, sent.long(16))
        val cfg = sent.msg(8)!!; assertEquals(2L, cfg.long(1)); assertEquals(8L * 1024 * 1024 * 1024, cfg.long(2))
    }

    @Test fun trailersOnlyErrorIsMappedAndMessageDecoded() = runBlocking {
        server.enqueue(token())
        server.enqueue(MockResponse().setHeader("grpc-status", "8").setHeader("grpc-message", "machine%20limit%20reached"))
        try { client().createMachine("b", BoxdSize(1, 4), null); fail() } catch (e: BoxdException) {
            assertEquals(BoxdStatus.RESOURCE_EXHAUSTED, e.code); assertTrue(e.message!!.contains("machine limit reached"))
        }
    }

    @Test fun expiredJwtIsReExchanged() = runBlocking {
        server.enqueue(token(exp = 1_030)); server.enqueue(ok(Proto.Writer().string(1, "a").bytes()))
        val c = client(); c.whoami()
        now = 1_100
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().string(1, "b").bytes()))
        assertEquals("b", c.whoami())
        assertEquals(4, server.requestCount)
    }

    @Test fun rejectedKeyIsReportedWithoutEchoingIt() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad bxd_secret"))
        try { client().whoami(); fail() } catch (e: BoxdException) { assertEquals(BoxdStatus.UNAUTHENTICATED, e.code); assertTrue(!e.message!!.contains("bxd_secret")) }
    }

    @Test fun execJoinsOutputAndTakesFinalExitCode() = runBlocking {
        server.enqueue(token())
        server.enqueue(ok(Proto.Writer().bytes(1, "hi ".toByteArray()).bytes(), Proto.Writer().bytes(1, "there".toByteArray()).varint(6, 3).bytes()))
        val r = client().exec("vm", "echo hi")
        assertEquals("hi there", r.output); assertEquals(3, r.exitCode)
    }

    @Test fun execHasItsOwnLongerTimeoutThanOtherCalls() = runBlocking {
        val slow = ok(Proto.Writer().bytes(1, "done".toByteArray()).varint(6, 0).bytes()).setHeadersDelay(1200, java.util.concurrent.TimeUnit.MILLISECONDS)
        server.enqueue(token()); server.enqueue(slow)
        assertEquals("done", BoxdGrpcWebClient("bxd_secret", base, base, nowSecs = { now }, execTimeoutMs = 10_000).exec("vm", "x").output)
        // and the Exec limit really is the one that applies
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().bytes(1, "late".toByteArray()).bytes()).setHeadersDelay(3000, java.util.concurrent.TimeUnit.MILLISECONDS))
        try {
            BoxdGrpcWebClient("bxd_secret", base, base, nowSecs = { now }, execTimeoutMs = 400).exec("vm", "x")
            fail("expected a timeout")
        } catch (e: BoxdException) { /* timed out as configured */ }
    }

    @Test fun destroyTreatsNotFoundAsDone() = runBlocking {
        server.enqueue(token()); server.enqueue(MockResponse().setHeader("grpc-status", "5"))
        client().destroyMachine("gone")
    }

    @Test fun createWithoutInlineMachineSetsTheLeaseItself() = runBlocking {
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().string(1, "vm_7").string(2, "box").string(6, "creating").bytes()))
        server.enqueue(ok(Proto.Writer().bytes()))
        client().createMachine("box", BoxdSize(1, 4), 1800)
        server.takeRequest(); server.takeRequest()
        val r = server.takeRequest()
        assertEquals("/boxd.api.v1.BoxdApi/SetDeleteAfter", r.path)
        val sent = r.body.readByteArray().let { Proto.fields(it.copyOfRange(5, it.size)) }
        assertEquals("vm_7", sent.str(1)); assertEquals(1800L, sent.long(2))
    }

    @Test fun replyWithoutStatusTrailerIsAnError() = runBlocking {
        val payload = Proto.Writer().bytes(1, "partial".toByteArray()).bytes()
        val b = frame(0, payload)
        server.enqueue(token()); server.enqueue(MockResponse().setBody(b))
        try { client().exec("vm", "x"); fail() } catch (e: BoxdException) { assertEquals(BoxdStatus.UNAVAILABLE, e.code) }
    }

    @Test fun truncatedFrameIsAnError() = runBlocking {
        server.enqueue(token()); server.enqueue(MockResponse().setBody(Buffer().writeByte(0).writeInt(50).writeUtf8("short")).setHeader("grpc-status", "0"))
        try { client().whoami(); fail() } catch (e: BoxdException) { assertEquals(BoxdStatus.UNAVAILABLE, e.code) }
    }

    @Test fun plusInErrorMessageIsKept() = runBlocking {
        server.enqueue(token()); server.enqueue(MockResponse().setHeader("grpc-status", "3").setHeader("grpc-message", "a+b%20c"))
        try { client().createMachine("b", BoxdSize(1, 4), null); fail() } catch (e: BoxdException) { assertTrue(e.message!!.contains("a+b c")) }
    }

    @Test fun refusedJwtIsReExchangedOnceThenRetried() = runBlocking {
        server.enqueue(token()); server.enqueue(MockResponse().setHeader("grpc-status", "16"))
        server.enqueue(token()); server.enqueue(ok(Proto.Writer().string(1, "u").bytes()))
        assertEquals("u", client().whoami())
        assertEquals(4, server.requestCount)
    }

    private fun region(id: String, name: String, endpoint: String, home: Boolean, state: String) =
        Proto.Writer().string(1, id).string(2, name).string(4, endpoint).apply { if (home) varint(8, 1) }.string(9, state).bytes()

    @Test fun regionsAreParsedWithSchemeAndEnabledState() = runBlocking {
        server.enqueue(token())
        server.enqueue(ok(Proto.Writer().bytes(1, region("fra", "Frankfurt", "boxd.sh:9443", true, "enabled")).bytes(1, region("nyc", "New York", "https://nyc.boxd.sh:9443", false, "available")).bytes()))
        val r = client().regions()
        assertEquals(listOf("fra", "nyc"), r.map { it.id })
        assertEquals("https://boxd.sh:9443", r[0].apiUrl); assertTrue(r[0].home && r[0].enabled)
        assertTrue(!r[1].enabled); assertEquals("available", r[1].orgState)
        server.takeRequest()
        assertEquals("/boxd.api.v1.BoxdApi/ListRegions", server.takeRequest().path)
    }

    @Test fun accountCallsGoHomeAndMachineCallsGoToTheRegion() = runBlocking {
        val home = MockWebServer().apply { start() }
        try {
            val homeUrl = home.url("/").toString()
            val c = BoxdGrpcWebClient("bxd_secret", base, base, nowSecs = { now }, homeUrl = homeUrl)
            server.enqueue(token())
            home.enqueue(ok(Proto.Writer().string(1, "usr").bytes()))
            assertEquals("usr", c.whoami())
            assertEquals("/boxd.api.v1.BoxdApi/Whoami", home.takeRequest().path)
            server.enqueue(ok(Proto.Writer().string(1, "vm").string(5, "running").bytes()))
            assertEquals("vm", c.machine("vm").id)
            server.takeRequest()
            assertEquals("/boxd.api.v1.BoxdApi/GetVm", server.takeRequest().path)
            assertEquals(1, home.requestCount)
        } finally { home.shutdown() }
    }
}
