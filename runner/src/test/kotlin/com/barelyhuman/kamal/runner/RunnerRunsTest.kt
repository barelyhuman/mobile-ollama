package com.barelyhuman.kamal.runner

import com.barelyhuman.kamal.agent.Message
import com.barelyhuman.kamal.agent.ModelClient
import com.barelyhuman.kamal.agent.ModelReply
import com.barelyhuman.kamal.agent.RemoteRuns
import com.barelyhuman.kamal.agent.RunSnapshot
import com.barelyhuman.kamal.agent.RunStatus
import com.barelyhuman.kamal.agent.RunnerRefused
import com.barelyhuman.kamal.agent.StartOutcome
import com.barelyhuman.kamal.agent.StartRun
import com.barelyhuman.kamal.agent.FinishReason
import com.barelyhuman.kamal.agent.eval.ScriptedModel
import com.barelyhuman.kamal.agent.eval.callMessage
import com.barelyhuman.kamal.agent.eval.toolCall
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** The agent loop hosted on the runner: a run that carries on without the phone. */
class RunnerRunsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val token = "t0ken-".repeat(8)
    private val secretKey = "sk-ollama-SECRET-4f9a1c"
    private lateinit var server: RunnerServer
    private lateinit var root: File
    private var script: List<Message> = emptyList()
    private var modelHook: (StartRun) -> ModelClient = { ScriptedModel(script) }

    @Before fun setUp() {
        root = tmp.newFolder("root")
        server = RunnerServer(token, root, host = "127.0.0.1", port = 0, models = ModelFactory { modelHook(it) }).start()
    }

    @After fun tearDown() = server.stop()

    private val url get() = "http://127.0.0.1:${server.boundPort}"
    private fun runs(tok: String = token) = RemoteRuns(url, tok)

    private fun request(
        text: String = "go", alwaysAllow: Boolean = false, history: List<Message> = listOf(Message.user(text)), key: String? = secretKey,
    ) = StartRun(
        baseUrl = "https://ollama.com", model = "m", apiKey = key, numCtx = 8192, temperature = 0.2,
        contextCharBudget = 40_000, alwaysAllow = alwaysAllow, notes = "", history = history,
    )

    private fun write(path: String, content: String) = callMessage(toolCall("write_file", "path" to path, "content" to content))

    private suspend fun until(what: String, from: Int = 0, ws: String = "ws", check: (RunSnapshot) -> Boolean): RunSnapshot = withTimeout(15_000) {
        while (true) {
            val s = runs().poll(ws, from)
            if (s != null && check(s)) return@withTimeout s
            delay(25)
        }
        @Suppress("UNREACHABLE_CODE") error(what)
    }

    @Test fun `health says this runner can host runs`() = runBlocking {
        assertEquals(2, runs().version())
    }

    @Test fun `a run carries on and finishes with nobody polling, and the whole transcript is there afterwards`() = runBlocking {
        script = listOf(write("a.txt", "one"), write("b.txt", "two"), Message.assistant("Wrote both."))
        assertEquals(StartOutcome.Started, runs().start("ws", request(alwaysAllow = true)))
        delay(1_500) // the phone is "off": nothing asks about the run meanwhile
        val s = runs().poll("ws", 0)!!
        assertEquals(RunStatus.Completed, s.status)
        assertTrue(s.finished)
        assertEquals(FinishReason.COMPLETED, s.finish)
        assertEquals(listOf("user", "assistant", "tool", "assistant", "tool", "assistant"), s.messages.map { it.role })
        assertEquals("Wrote both.", s.messages.last().content)
        assertEquals("one", File(root, "ws/a.txt").readText())
        assertEquals("two", File(root, "ws/b.txt").readText())
    }

    @Test fun `polling from a message count returns only what is new`() = runBlocking {
        script = listOf(write("a.txt", "one"), Message.assistant("Done."))
        runs().start("ws", request(alwaysAllow = true))
        val all = until("finish") { it.finished }
        val tail = runs().poll("ws", 3)!!
        assertEquals(3, tail.from)
        assertEquals(all.total, tail.total)
        assertEquals(all.messages.drop(3), tail.messages)
        assertEquals("a count past the end is clamped, not an error", emptyList<Message>(), runs().poll("ws", 999)!!.messages)
    }

    @Test fun `without always allow a write waits for the phone however long that takes, then continues on approval`() = runBlocking {
        script = listOf(write("a.txt", "one"), Message.assistant("Done."))
        runs().start("ws", request())
        val waiting = until("approval") { it.status == RunStatus.WaitingApproval }
        assertEquals("write_file", waiting.pending!!.toolName)
        assertTrue(waiting.pending!!.preview.startsWith("a.txt"))
        delay(600)
        assertEquals("still waiting, not denied", RunStatus.WaitingApproval, runs().poll("ws", 0)!!.status)
        assertFalse(File(root, "ws/a.txt").exists())

        runs().approve("ws", true)
        val done = until("finish") { it.finished }
        assertEquals(RunStatus.Completed, done.status)
        assertEquals("one", File(root, "ws/a.txt").readText())
    }

    @Test fun `denying tells the model and nothing is written`() = runBlocking {
        script = listOf(write("a.txt", "one"), Message.assistant("Not done."))
        runs().start("ws", request())
        until("approval") { it.status == RunStatus.WaitingApproval }
        runs().approve("ws", false)
        val done = until("finish") { it.finished }
        assertFalse(File(root, "ws/a.txt").exists())
        assertTrue(done.messages.first { it.role == "tool" }.content.startsWith("error"))
    }

    @Test fun `turning always allow on releases a request that is already waiting`() = runBlocking {
        script = listOf(write("a.txt", "one"), Message.assistant("Done."))
        runs().start("ws", request())
        until("approval") { it.status == RunStatus.WaitingApproval }
        runs().setAlwaysAllow("ws", true)
        until("finish") { it.status == RunStatus.Completed }
        assertEquals("one", File(root, "ws/a.txt").readText())
    }

    @Test fun `stop ends the run and kills the command that was running`() = runBlocking {
        val marker = File(root, "ws/finished.txt")
        script = listOf(callMessage(toolCall("run_command", "command" to "sleep 30 && echo x > finished.txt")), Message.assistant("never"))
        runs().start("ws", request(alwaysAllow = true))
        until("tool running") { it.tool?.name == "run_command" }
        val started = System.nanoTime()
        runs().stop("ws")
        val s = until("stopped") { it.finished }
        assertEquals(RunStatus.Stopped, s.status)
        assertTrue("stopped promptly, not after the command", (System.nanoTime() - started) < 10_000_000_000L)
        delay(500)
        assertFalse(marker.exists())
        // the transcript stays valid: every tool call has a result
        val calls = s.messages.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }
        assertEquals(calls, s.messages.count { it.role == "tool" })
    }

    @Test fun `a second run in the same workspace is refused while one is going, and allowed once it is over`() = runBlocking {
        script = listOf(write("a.txt", "one"), Message.assistant("Done."))
        runs().start("ws", request())
        until("approval") { it.status == RunStatus.WaitingApproval }
        assertEquals(StartOutcome.AlreadyRunning, runs().start("ws", request()))
        assertEquals("other workspaces are independent", StartOutcome.Started, runs().start("other", request()))
        runs().approve("ws", true)
        until("finish") { it.finished }
        script = listOf(Message.assistant("Again."))
        assertEquals(StartOutcome.Started, runs().start("ws", request(history = listOf(Message.user("again")))))
        assertEquals("Again.", until("finish2") { it.finished }.messages.last().content)
    }

    @Test fun `no run, wrong token and a bad workspace id are answered plainly`() = runBlocking {
        assertNull(runs().poll("nothing-here", 0))
        try { runs("wrong".repeat(10)).poll("ws", 0); fail("should be refused") } catch (e: RunnerRefused) { assertEquals(401, e.status) }
        try { runs().poll("bad id!", 0); fail("should be refused") } catch (e: RunnerRefused) { assertEquals(400, e.status) }
    }

    @Test fun `a model failure ends the run as failed and names where the request came from`() = runBlocking {
        modelHook = { object : ModelClient {
            override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, onText: (String) -> Unit): ModelReply = throw IOException("Unable to resolve host")
        } }
        runs().start("ws", request())
        val s = until("failed") { it.finished }
        assertEquals(RunStatus.Failed, s.status)
        assertEquals(FinishReason.MODEL_ERROR, s.finish)
        assertTrue(s.error!!, s.error!!.contains("Unable to resolve host") && s.error!!.contains("https://ollama.com") && s.error!!.contains("your machine"))
    }

    @Test fun `the agent's notes are carried back to the phone`() = runBlocking {
        script = listOf(callMessage(toolCall("remember", "note" to "The user likes tabs.")), Message.assistant("Noted."))
        runs().start("ws", request(alwaysAllow = true))
        assertTrue(until("finish") { it.finished }.notes!!.contains("The user likes tabs."))
    }

    @Test fun `the ollama key is used for the model but never appears in a reply or on disk`() = runBlocking {
        var seenKey: String? = null
        modelHook = { r -> seenKey = r.apiKey; ScriptedModel(listOf(write("a.txt", "one"), Message.assistant("Done."))) }
        runs().start("ws", request(alwaysAllow = true, key = secretKey))
        val s = until("finish") { it.finished }
        assertEquals("the model client really got the key", secretKey, seenKey)

        val replies = listOf(
            runs().poll("ws", 0)!!.toString(),
            Request.Builder().url("$url/v1/runs/ws?from=0").header("Authorization", "Bearer $token").build().let { OkHttpClient().newCall(it).execute().use { r -> r.body!!.string() } },
            s.toString(),
        )
        for (r in replies) assertFalse("key in a reply", r.contains(secretKey))
        val leaked = root.walkTopDown().filter { it.isFile }.filter { runCatching { it.readText().contains(secretKey) }.getOrDefault(false) }.toList()
        assertTrue("key written to disk: $leaked", leaked.isEmpty())
        assertFalse(request().toString().contains(secretKey))
    }
}
