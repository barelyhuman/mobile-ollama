package com.barelyhuman.mobileollama.bootstrap.digitalocean

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class DigitalOceanClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: DigitalOceanClient

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        api = DigitalOceanClient("dop_v1_secret", server.url("/").toString())
    }

    @After fun tearDown() = server.shutdown()

    private fun failure(code: Int, body: String, block: suspend () -> Unit): DigitalOceanException {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
        try { runBlocking { block() }; fail("expected an error") } catch (e: DigitalOceanException) { return e }
        throw AssertionError()
    }

    @Test fun `create sends the droplet request with the bearer token and returns the droplet`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"droplet":{"id":3164444,"name":"box","status":"new","networks":{"v4":[],"v6":[]},"extra":1}}"""))
        val d = api.createDroplet("box", "nyc3", "s-1vcpu-2gb", "ubuntu-24-04-x64", "#cloud-config\nruncmd: []\n")
        assertEquals(DoDroplet(3164444, "box", "new", null), d)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v2/droplets", req.path)
        assertEquals("Bearer dop_v1_secret", req.getHeader("Authorization"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
        val body = req.body.readUtf8()
        for (part in listOf("\"name\":\"box\"", "\"region\":\"nyc3\"", "\"size\":\"s-1vcpu-2gb\"", "\"image\":\"ubuntu-24-04-x64\"", "\"user_data\":\"#cloud-config\\nruncmd: []\\n\"")) {
            assertTrue("$part in $body", body.contains(part))
        }
    }

    @Test fun `an active droplet exposes its public ipv4 and ignores private ones`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"droplet":{"id":1,"name":"b","status":"active","networks":{"v4":[{"ip_address":"10.0.0.5","type":"private"},{"ip_address":"203.0.113.9","type":"public"}]}}}"""))
        val d = api.droplet(1)
        assertEquals("203.0.113.9", d.publicIpv4)
        assertEquals("/v2/droplets/1", server.takeRequest().path)
    }

    @Test fun `regions and sizes are parsed with prices`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"regions":[{"slug":"nyc3","name":"New York 3","available":true,"sizes":["s-1vcpu-1gb"]},{"slug":"old1","name":"Old","available":false}]}"""))
        server.enqueue(MockResponse().setBody("""{"sizes":[{"slug":"s-1vcpu-2gb","memory":2048,"vcpus":1,"disk":50,"transfer":2,"price_monthly":12.0,"price_hourly":0.01786,"regions":["nyc3","sfo3"],"available":true}]}"""))
        assertEquals(listOf(DoRegion("nyc3", "New York 3", true), DoRegion("old1", "Old", false)), api.regions())
        val size = api.sizes().single()
        assertEquals(12.0, size.monthlyUsd, 0.0)
        assertEquals("1 vCPU, 2 GB RAM, 50 GB disk", size.label)
        assertEquals("/v2/regions?per_page=200", server.takeRequest().path)
        assertEquals("/v2/sizes?per_page=200", server.takeRequest().path)
    }

    @Test fun `delete works, and a droplet that is already gone counts as deleted`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteDroplet(7)
        assertEquals("DELETE", server.takeRequest().method)
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"id":"not_found","message":"The resource you requested could not be found."}"""))
        api.deleteDroplet(7)
    }

    @Test fun `errors are explained in plain language`() {
        assertTrue(failure(401, """{"id":"unauthorized","message":"Unable to authenticate you"}""") { api.regions() }.message!!.contains("did not accept that token"))
        val forbidden = failure(403, """{"id":"forbidden","message":"You are not authorized to perform this operation"}""") { api.droplet(1) }
        assertTrue(forbidden.message!!, forbidden.message!!.contains("not allowed") && forbidden.message!!.contains("droplet create, read and delete") && forbidden.message!!.contains("snapshots and VPCs"))
        assertEquals(403, forbidden.status)
        assertEquals("You have reached the limit on the number of Droplets", failure(422, """{"id":"unprocessable_entity","message":"You have reached the limit on the number of Droplets"}""") { api.createDroplet("a", "r", "s", "i", "u") }.message)
        assertTrue(failure(429, "{}") { api.sizes() }.message!!.contains("limiting requests"))
        assertTrue(failure(502, "<html>bad gateway</html>") { api.sizes() }.message!!.contains("HTTP 502"))
    }

    @Test fun `delete failures other than not-found are reported`() {
        assertEquals(403, failure(403, "{}") { api.deleteDroplet(1) }.status)
    }

    @Test fun `an unreachable DigitalOcean is a readable error`() {
        val offline = DigitalOceanClient("t", "http://127.0.0.1:1")
        try { runBlocking { offline.regions() }; fail() } catch (e: DigitalOceanException) {
            assertTrue(e.message, e.message!!.startsWith("Could not reach DigitalOcean"))
        }
    }

    @Test fun `the token never appears in an error message`() {
        val e = failure(401, """{"message":"token dop_v1_secret is bad"}""") { api.regions() }
        assertFalse(e.message!!.contains("dop_v1_secret"))
    }

    @Test fun `suggested sizes are cheap shared machines with enough memory that exist in the region`() {
        fun size(slug: String, mem: Int, price: Double, regions: List<String> = listOf("nyc3"), available: Boolean = true) =
            DoSize(slug, mem, 1, 25, price, price / 720, regions, available)
        val all = listOf(
            size("s-1vcpu-1gb", 1024, 6.0), size("s-2vcpu-4gb", 4096, 24.0), size("s-1vcpu-2gb", 2048, 12.0), size("s-2vcpu-2gb", 2048, 18.0),
            size("c-4", 8192, 42.0), size("s-1vcpu-2gb-amd", 2048, 14.0, regions = listOf("sfo3")), size("s-8vcpu-16gb", 16384, 96.0, available = false),
            size("s-4vcpu-8gb", 8192, 48.0),
        )
        assertEquals(listOf("s-1vcpu-2gb", "s-2vcpu-2gb", "s-2vcpu-4gb"), suggestedSizes(all, "nyc3").map { it.slug })
        assertEquals(listOf("s-1vcpu-2gb-amd"), suggestedSizes(all, "sfo3").map { it.slug })
        assertTrue(suggestedSizes(all, "nowhere").isEmpty())
    }

    private fun answering(forbidden: Set<String>, other: Map<String, Int> = emptyMap()) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?')
                other[path]?.let { return MockResponse().setResponseCode(it).setBody("{}") }
                return if (path in forbidden) MockResponse().setResponseCode(403).setBody("""{"id":"forbidden","message":"You are not authorized to perform this operation"}""")
                else MockResponse().setBody("{}")
            }
        }
    }

    @Test fun `a token with every read permission passes the check`() = runBlocking {
        answering(emptySet())
        assertTrue(api.missingPermissions().isEmpty())
    }

    @Test fun `missing permissions are named so they can be added before anything is created`() = runBlocking {
        answering(setOf("/v2/images", "/v2/vpcs", "/v2/actions"))
        assertEquals(listOf("actions read", "image read", "vpc read"), api.missingPermissions())
    }

    @Test fun `the check reads only and never creates anything`() = runBlocking {
        answering(emptySet())
        api.missingPermissions()
        val methods = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }.map { it.method }.toList()
        assertEquals(5, methods.size)
        assertTrue(methods.all { it == "GET" })
    }

    @Test fun `a rejected token during the check is an error, not a missing permission`() {
        answering(emptySet(), other = mapOf("/v2/images" to 401))
        try { runBlocking { api.missingPermissions() }; fail() } catch (e: DigitalOceanException) {
            assertEquals(401, e.status)
        }
    }
}

