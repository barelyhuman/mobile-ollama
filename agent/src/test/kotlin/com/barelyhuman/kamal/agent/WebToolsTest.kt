package com.barelyhuman.kamal.agent

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebToolsTest {
    private lateinit var server: MockWebServer
    private val search by lazy { WebSearch(HttpOllamaWeb({ "key" }, apiBase = server.url("/"))) }
    private val fetch by lazy { WebFetch(HttpOllamaWeb({ "key" }, apiBase = server.url("/"))) }

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    @Test fun `web tools are registered with expected signatures`() {
        val names = webTools({ "k" }).associateBy { it.name }
        assertEquals(2, names.size)
        assertTrue(names.containsKey("web_search"))
        assertFalse(names.getValue("web_search").readOnly)
        assertEquals("web_search(query: string, max_results?: integer)", names.getValue("web_search").signature())
        assertEquals("web_fetch(url: string)", names.getValue("web_fetch").signature())
    }

    @Test fun `search rejects empty query`() = runTest {
        try {
            search.execute(Args(mapOf("query" to "  ")))
            org.junit.Assert.fail("expected ToolException")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("empty"))
        }
    }

    @Test fun `search without api key is a clear error`() = runTest {
        val tool = WebSearch(HttpOllamaWeb(apiKey = { null }))
        try {
            tool.execute(Args(mapOf("query" to "test")))
            org.junit.Assert.fail("expected ToolException")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("API key"))
        }
    }

    @Test fun `search formats numbered results`() = runTest {
        server.enqueue(MockResponse().setBody("""{"results":[{"title":"A","url":"https://a","content":"snippet a"}]}"""))
        val out = search.execute(Args(mapOf("query" to "hello", "max_results" to 5))).output
        assertTrue(out.startsWith("1. A"))
        assertTrue(out.contains("https://a"))
        assertTrue(out.contains("snippet a"))
        val req = server.takeRequest()
        assertEquals("/api/web_search", req.path)
        assertEquals("Bearer key", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("\"query\":\"hello\""))
    }

    @Test fun `rate limit becomes a tool error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"slow down"}"""))
        try {
            search.execute(Args(mapOf("query" to "x")))
            org.junit.Assert.fail("expected ToolException")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("rate limit"))
        }
    }

    @Test fun `offline is a tool error`() = runTest {
        server.shutdown()
        try {
            search.execute(Args(mapOf("query" to "x")))
            org.junit.Assert.fail("expected ToolException")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("could not reach"))
        }
    }

    @Test fun `search output respects the char cap`() = runTest {
        val stub = FakeOllamaWeb(
            onSearch = { _, max ->
                WebSearchResponse((1..max).map { WebSearchHit("Title number $it is long", "https://example.test/$it", "snippet ".repeat(200)) })
            },
        )
        val out = WebSearch(stub, maxChars = 2_000).execute(Args(mapOf("query" to "many", "max_results" to 10))).output
        assertTrue("${out.length}", out.length <= 2_100)
        assertTrue(out.contains("more results not shown"))
    }

    @Test fun `fetch requires url`() = runTest {
        try {
            fetch.execute(Args(mapOf("url" to "")))
            org.junit.Assert.fail("expected ToolException")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("empty"))
        }
    }

    @Test fun `fetch hits web_fetch only on the configured host`() = runTest {
        server.enqueue(MockResponse().setBody("""{"title":"Page","content":"body","links":["https://x"]}"""))
        val out = fetch.execute(Args(mapOf("url" to "https://example.com/doc"))).output
        assertTrue(out.contains("title: Page"))
        assertTrue(out.contains("body"))
        val req = server.takeRequest()
        assertEquals("/api/web_fetch", req.path)
        assertTrue(req.body.readUtf8().contains("example.com/doc"))
    }
}