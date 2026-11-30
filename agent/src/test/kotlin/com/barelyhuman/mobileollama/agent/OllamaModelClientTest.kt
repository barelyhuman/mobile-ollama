package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OllamaModelClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun client(key: String? = null, options: ModelOptions = ModelOptions()) =
        OllamaModelClient(server.url("/").toString(), "m", key, options)

    @Test fun `streams text and collects usage`() = runTest {
        server.enqueue(MockResponse().setBody(
            """
            {"message":{"role":"assistant","content":"Hel"},"done":false}

            {"message":{"role":"assistant","content":"lo"},"done":false}
            {"message":{"role":"assistant","content":""},"done":true,"prompt_eval_count":42,"eval_count":7}
            """.trimIndent() + "\n",
        ))
        val seen = StringBuilder()
        val reply = client().chat(listOf(Message.user("hi")), emptyList()) { seen.append(it) }
        assertEquals("Hello", reply.message.content)
        assertEquals("Hello", seen.toString())
        assertNull(reply.message.toolCalls)
        assertEquals(42, reply.promptTokens)
        assertEquals(7, reply.completionTokens)
    }

    @Test fun `native tool calls are parsed with object arguments`() = runTest {
        server.enqueue(MockResponse().setBody(
            """{"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"read_file","arguments":{"path":"a.txt"}}}]},"done":true}""" + "\n",
        ))
        val call = client().chat(listOf(Message.user("x")), emptyList()).message.toolCalls!!.single().function
        assertEquals("read_file", call.name)
        assertEquals("a.txt", call.arguments.jsonObject["path"]!!.jsonPrimitive.content)
    }

    @Test fun `request carries tools, options, history with tool results and bearer key`() = runTest {
        server.enqueue(MockResponse().setBody("""{"message":{"role":"assistant","content":"ok"},"done":true}""" + "\n"))
        val history = listOf(
            Message.user("go"),
            Message.assistant("", listOf(ToolCall(FunctionCall("list_dir", kotlinx.serialization.json.JsonObject(emptyMap()))))),
            Message.tool("list_dir", "a.txt"),
        )
        client("sekret", ModelOptions(numCtx = 8192, temperature = 0.0, seed = 3)).chat(history, listOf(ListDir(Workspace(createTempDir())).spec()))

        val req = server.takeRequest()
        assertEquals("Bearer sekret", req.getHeader("Authorization"))
        assertEquals("/api/chat", req.path)
        val body = AgentJson.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("m", body["model"]!!.jsonPrimitive.content)
        assertEquals("8192", body["options"]!!.jsonObject["num_ctx"]!!.jsonPrimitive.content)
        assertEquals("3", body["options"]!!.jsonObject["seed"]!!.jsonPrimitive.content)
        assertEquals("list_dir", body["tools"]!!.toString().let { Regex("\"name\":\"(\\w+)\"").find(it)!!.groupValues[1] })
        val msgs = body["messages"].toString()
        assertTrue(msgs, msgs.contains("\"tool_calls\"") && msgs.contains("\"tool_name\":\"list_dir\""))
        assertTrue(msgs, !msgs.contains("\"tool_calls\":null"))
    }

    @Test fun `no key means no auth header and no tools field when there are none`() = runTest {
        server.enqueue(MockResponse().setBody("""{"message":{"role":"assistant","content":"ok"},"done":true}""" + "\n"))
        client().chat(listOf(Message.user("x")), emptyList())
        val req = server.takeRequest()
        assertNull(req.getHeader("Authorization"))
        assertTrue(!req.body.readUtf8().contains("\"tools\""))
    }

    @Test fun `401 and mid-stream errors surface as OllamaException`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized"}"""))
        try { client().chat(listOf(Message.user("x")), emptyList()); fail() } catch (e: OllamaException) {
            assertEquals("HTTP 401: Unauthorized (missing or invalid API key)", e.message)
        }
        server.enqueue(MockResponse().setBody("""{"error":"model unloaded"}""" + "\n"))
        try { client().chat(listOf(Message.user("x")), emptyList()); fail() } catch (e: OllamaException) {
            assertEquals("model unloaded", e.message)
        }
    }

    @Test fun `listModels parses tags`() = runTest {
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"glm-5.2","size":1,"extra":1},{"name":"hy4"}]}"""))
        assertEquals(listOf("glm-5.2", "hy4"), client().listModels().map { it.name })
        assertEquals("/api/tags", server.takeRequest().path)
    }

    private fun fast() = OllamaModelClient(server.url("/").toString(), "m", null, ModelOptions(), maxRetries = 2, retryDelayMs = 1)
    private val okBody = """{"message":{"role":"assistant","content":"ok"},"done":true}""" + "\n"

    @Test fun `transient server errors are retried`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"Internal Server Error"}"""))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(okBody))
        assertEquals("ok", fast().chat(listOf(Message.user("x")), emptyList()).message.content)
        assertEquals(3, server.requestCount)
    }

    @Test fun `gives up after max retries and reports the last error`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"boom"}""")) }
        try { fast().chat(listOf(Message.user("x")), emptyList()); fail() } catch (e: OllamaException) {
            assertEquals(500, e.status)
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun `client errors are not retried`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized"}"""))
        try { fast().chat(listOf(Message.user("x")), emptyList()); fail() } catch (e: OllamaException) {
            assertEquals(401, e.status)
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun `model capabilities are read when the server sends them and absent ones mean unknown`() = runTest {
        server.enqueue(MockResponse().setBody(
            """{"models":[{"name":"glm","capabilities":["completion","tools","thinking"]},{"name":"clef","capabilities":["decision","vision"]},{"name":"old-server-model"}]}""",
        ))
        val (tools, noTools, unknown) = client().listModels()
        assertEquals(listOf("completion", "tools", "thinking"), tools.capabilities)
        assertTrue(tools.supportsTools)
        assertTrue("a model that lists capabilities without tools cannot run the agent", !noTools.supportsTools)
        assertTrue("no capability list is unknown, so it stays usable", unknown.capabilities.isEmpty() && unknown.supportsTools)
    }
}

