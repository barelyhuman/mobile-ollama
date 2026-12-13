package com.barelyhuman.kamal.assistant

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WebToolsTest {
    private val resultsPage = """
        <div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa%3Fx%3D1&amp;rut=abc">First &amp; best</a>
        <a class="result__snippet" href="x">A <b>great</b> page   about things</a></div>
        <div class="result"><a class="result__a" href="https://plain.example.org/b">Second</a>
        <a class="result__snippet" href="y">Another snippet</a></div>
    """.trimIndent()

    private fun client(server: MockWebServer, allowPrivate: Boolean = true) =
        HttpWebClient(searchUrl = server.url("/html/"), allowPrivateHosts = allowPrivate)

    @Test fun `search results are parsed, unwrapped and cleaned`() {
        val hits = HttpWebClient.parseSearch(resultsPage)
        assertEquals(listOf("First & best", "Second"), hits.map { it.title })
        assertEquals("https://example.com/a?x=1", hits[0].url)
        assertEquals("A great page about things", hits[0].snippet)
        assertEquals("https://plain.example.org/b", hits[1].url)
    }

    @Test fun `the search tool asks with the query and lists results`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(resultsPage))
            val tool = WebSearch(client(server))
            val out = tool.execute(Args(mapOf("query" to "kotlin flows"))).output
            assertEquals("kotlin flows", server.takeRequest().requestUrl!!.queryParameter("q"))
            assertTrue(out, out.startsWith("1. First & best\n   https://example.com/a?x=1"))
            assertTrue(out.contains("Second"))
        }
    }

    @Test fun `an empty result list and a failing search are reported plainly`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<html></html>"))
            assertEquals("no results for: zzz", WebSearch(client(server)).execute(Args(mapOf("query" to "zzz"))).output)
            server.enqueue(MockResponse().setResponseCode(503))
            val e = runCatching { WebSearch(client(server)).execute(Args(mapOf("query" to "zzz"))) }.exceptionOrNull()
            assertTrue(e is ToolException && e.message!!.contains("503"))
        }
    }

    @Test fun `fetch returns readable text without scripts or markup`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<html><head><title>t</title><style>p{}</style></head><body><script>var x=1;</script><h1>Hello there.</h1><p>Some &amp; text.</p></body></html>"))
            val page = client(server).fetch(server.url("/p").toString())
            assertEquals("Hello there.\nSome & text.", page.text)
        }
    }

    @Test fun `redirects are followed by hand and capped`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/two"))
            server.enqueue(MockResponse().setBody("<p>arrived at the redirect target page.</p>"))
            assertEquals("arrived at the redirect target page.", client(server).fetch(server.url("/one").toString()).text)
            repeat(5) { server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/loop")) }
            assertTrue(runCatching { client(server).fetch(server.url("/loop").toString()) }.exceptionOrNull()!!.message!!.contains("redirects"))
        }
    }

    @Test fun `local and private addresses are refused`() = runTest {
        val web = HttpWebClient()
        for (url in listOf("http://127.0.0.1/", "http://localhost:8080/x", "http://192.168.1.1/admin", "http://10.0.0.5/", "http://169.254.169.254/latest/meta-data/", "http://[::1]/")) {
            val e = runCatching { web.fetch(url) }.exceptionOrNull()
            assertTrue("$url -> $e", e is IOException && e.message!!.contains("local network"))
        }
        assertTrue(runCatching { web.fetch("ftp://example.com/") }.exceptionOrNull() is IOException)
        assertTrue(runCatching { web.fetch("not a url") }.exceptionOrNull() is IOException)
    }

    @Test fun `the fetch tool reports failures as tool errors`() = runTest {
        val e = runCatching { WebFetch(HttpWebClient()).execute(Args(mapOf("url" to "http://127.0.0.1/"))) }.exceptionOrNull()
        assertTrue(e is ToolException && e.message!!.startsWith("error: could not fetch"))
    }
}
