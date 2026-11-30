package com.barelyhuman.mobileollama.bootstrap

import com.barelyhuman.mobileollama.agent.ArgsResult
import com.barelyhuman.mobileollama.agent.RemoteToolbox
import com.barelyhuman.mobileollama.agent.ToolException
import com.barelyhuman.mobileollama.agent.validateArgs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Sets up a REAL machine over SSH (installs packages, creates a systemd service), then works through the
 * runner exactly as the app would. Only runs when E2E_SSH_USER and E2E_SSH_KEY are set, so use a throwaway VM
 * (CI does). E2E_SSH_HOST defaults to 127.0.0.1.
 */
class BootstrapE2ETest {
    private val user = System.getenv("E2E_SSH_USER")
    private val keyFile = System.getenv("E2E_SSH_KEY")
    private val host = System.getenv("E2E_SSH_HOST") ?: "127.0.0.1"
    private val dist get() = File(System.getProperty("runner.dist")).readBytes()

    private fun setUp(): BootstrapResult {
        assumeTrue("set E2E_SSH_USER and E2E_SSH_KEY to run", user != null && keyFile != null)
        val shell = SshShell.connect(SshTarget(host, 22, user), SshAuth.Key(File(keyFile).readText()), { _, _ -> true })
        return shell.use { RunnerBootstrapper(dist).run(it, host) { step -> println("bootstrap: $step") } }
    }

    private suspend fun RemoteToolbox.run(command: String): String {
        val tool = tools().first { it.name == "run_command" }
        val ok = validateArgs(tool, buildJsonObject { put("command", command) }) as ArgsResult.Ok
        return tool.execute(ok.args).output
    }

    @Test fun `a fresh machine becomes a working workspace and a second run rotates the credentials`() = runBlocking {
        val first = setUp()
        val box = RemoteToolbox(first.url, first.token, "e2e", first.certSha256)
        assertEquals(6, box.check())
        assertEquals("hi\n[exit code 0]", box.run("echo hi"))
        assertEquals("mobile-runner\n[exit code 0]", box.run("id -un"))
        assertTrue(box.run("git init -q && echo a > a && git add a && git commit -qm first && git log --format=%s").contains("first\n[exit code 0]"))
        assertTrue(box.run("python3 -c 'print(6*7)'").startsWith("42"))
        assertTrue("the service is hardened", box.run("touch /etc/should-not-work 2>&1").contains("exit code 1"))

        // a wrong pin must not connect
        try { RemoteToolbox(first.url, first.token, "e2e", "ab".repeat(32)).check(); fail() } catch (_: ToolException) {}
        // a wrong token must not work
        try { RemoteToolbox(first.url, "x".repeat(64), "e2e", first.certSha256).check(); fail() } catch (e: ToolException) { assertTrue(e.message!!.contains("rejected")) }

        // running setup again (an update) replaces the token and the certificate
        val second = setUp()
        assertTrue(first.token != second.token && first.certSha256 != second.certSha256)
        assertEquals(6, RemoteToolbox(second.url, second.token, "e2e", second.certSha256).check())
        try { RemoteToolbox(first.url, first.token, "e2e", first.certSha256).check(); fail("old credentials still work") } catch (_: ToolException) {}
    }
}
