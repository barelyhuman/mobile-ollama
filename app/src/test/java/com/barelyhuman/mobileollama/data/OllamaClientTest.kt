package com.barelyhuman.mobileollama.data

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OllamaClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun client(key: String? = null) = OllamaClient(server.url("/").toString(), key)

    @Test fun `listModels parses tags and sends no auth without a key`() = runTest {
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"gpt-oss:120b","size":1,"extra":true},{"name":"glm-5.2"}]}"""))

        val models = client().listModels()

        assertEquals(listOf("gpt-oss:120b", "glm-5.2"), models.map { it.name })
        val req = server.takeRequest()
        assertEquals("/api/tags", req.path)
        assertNull(req.getHeader("Authorization"))
    }

    @Test fun `api key is sent as bearer token`() = runTest {
        server.enqueue(MockResponse().setBody("""{"models":[]}"""))

        client("secret-key").listModels()

        assertEquals("Bearer secret-key", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun `base url path prefix is preserved`() = runTest {
        server.enqueue(MockResponse().setBody("""{"models":[]}"""))

        OllamaClient(server.url("/ollama/").toString()).listModels()

        assertEquals("/ollama/api/tags", server.takeRequest().path)
    }

    @Test fun `chat streams ndjson chunks until done`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"model":"m","message":{"role":"assistant","content":"Hel"},"done":false}

                {"model":"m","message":{"role":"assistant","content":"lo"},"done":false}
                {"model":"m","message":{"role":"assistant","content":""},"done":true,"done_reason":"stop","eval_count":3}
                """.trimIndent() + "\n",
            ),
        )

        val chunks = client("k").chat("m", listOf(ChatMessage("user", "hi"))).toList()

        assertEquals("Hello", chunks.joinToString("") { it.message?.content.orEmpty() })
        assertTrue(chunks.last().done)
        assertEquals("stop", chunks.last().doneReason)
        val req = server.takeRequest()
        assertEquals("/api/chat", req.path)
        val body = req.body.readUtf8()
        assertTrue(body, body.contains(""""model":"m""""))
        assertTrue(body, body.contains(""""stream":true"""))
        assertTrue(body, body.contains(""""role":"user","content":"hi""""))
    }

    @Test fun `401 surfaces a helpful message`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized"}"""))

        try {
            client().chat("m", listOf(ChatMessage("user", "hi"))).toList()
            fail("expected OllamaException")
        } catch (e: OllamaException) {
            assertEquals(401, e.status)
            assertEquals("HTTP 401: Unauthorized (missing or invalid API key)", e.message)
        }
    }

    @Test fun `non-json error body falls back to raw text`() = runTest {
        server.enqueue(MockResponse().setResponseCode(502).setBody("bad gateway"))

        try {
            client().listModels()
            fail("expected OllamaException")
        } catch (e: OllamaException) {
            assertEquals("HTTP 502: bad gateway", e.message)
        }
    }

    @Test fun `error chunk mid-stream is thrown`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                "{\"message\":{\"role\":\"assistant\",\"content\":\"a\"},\"done\":false}\n{\"error\":\"model unloaded\"}\n",
            ),
        )

        val seen = mutableListOf<ChatChunk>()
        try {
            client().chat("m", emptyList()).collect { seen += it }
            fail("expected OllamaException")
        } catch (e: OllamaException) {
            assertEquals("model unloaded", e.message)
        }
        assertEquals(1, seen.size)
    }
}
