package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunCommandTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ws by lazy { Workspace(tmp.newFolder("ws")) }
    private val tool by lazy { RunCommand(ws) }

    private fun run(command: String, timeout: Int? = null): ToolResult = runBlocking {
        val raw = buildJsonObject { put("command", command); if (timeout != null) put("timeout_seconds", timeout) }
        val ok = validateArgs(tool, raw) as ArgsResult.Ok
        try { tool.execute(ok.args) } catch (e: ToolException) { ToolResult(e.message!!, true) }
    }

    private fun running(marker: String) = ProcessHandle.allProcesses().anyMatch { p -> p.info().commandLine().orElse("").contains(marker) }

    @Test fun `returns output and exit code`() {
        assertEquals("hi\n[exit code 0]", run("echo hi").output)
        val failed = run("echo bad; exit 3")
        assertEquals("bad\n[exit code 3]", failed.output)
        assertFalse("a failing command is information, not a tool error", failed.isError)
    }

    @Test fun `stderr is included and silent commands still report`() {
        assertEquals("oops\n[exit code 0]", run("echo oops 1>&2").output)
        assertEquals("[exit code 0]", run("true").output)
    }

    @Test fun `runs in the workspace and home is the workspace`() {
        assertEquals("${ws.root.path}\n${ws.root.path}\n[exit code 0]", run("pwd; echo \$HOME").output)
    }

    @Test fun `each call is a fresh shell`() {
        run("cd /tmp; export FOO=1")
        assertEquals("${ws.root.path}||\n[exit code 0]", run("echo \"\$PWD|\$FOO|\"").output)
    }

    @Test fun `the environment is scrubbed`() {
        val inherited = System.getenv().keys - setOf("PATH", "HOME", "LANG", "TERM", "PWD", "_", "SHLVL", "OLDPWD") // bash sets the last three itself
        val lines = run("env").output.lines().map { it.substringBefore('=') }
        assertTrue("leaked: ${inherited.filter { it in lines }}", inherited.none { it in lines })
    }

    @Test fun `stdin is empty so reading input does not hang`() {
        assertEquals("[exit code 0]", run("cat").output)
    }

    @Test fun `timeout kills the command and its children`() {
        val started = System.nanoTime()
        val r = run("sleep 29 & sleep 29; echo unreachable", timeout = 1)
        assertTrue(r.output, r.isError && r.output.contains("timed out after 1 seconds"))
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 8_000_000_000)
        Thread.sleep(300)
        assertFalse("children survived", running("sleep 29"))
    }

    @Test fun `cancelling the call kills the process`() = runBlocking {
        val job = launch(Dispatchers.Default) { run("sleep 28") }
        delay(600)
        assertTrue(running("sleep 28"))
        job.cancelAndJoin()
        delay(300)
        assertFalse("process survived cancellation", running("sleep 28"))
    }

    @Test fun `long output keeps the start and the end`() {
        val out = run("seq 1 20000").output
        assertTrue(out.startsWith("1\n2\n3\n"))
        assertTrue(out.contains("characters omitted"))
        assertTrue(out.endsWith("20000\n[exit code 0]"))
        assertTrue("${out.length} chars", out.length < 8_000)
    }

    @Test fun `git works with a default identity`() {
        val r = run("git init -q && echo a > a && git add a && git commit -qm first && git log --format=%an:%s")
        assertEquals("Agent:first\n[exit code 0]", r.output)
    }

    @Test fun `blank command and failed start are tool errors`() {
        assertTrue(run("  ").output.contains("command is empty"))
        assertTrue(run("nonexistent-binary-xyz").output.contains("[exit code 127]"))
    }

    @Test fun `shell tool is never read-only and has flat params`() {
        assertFalse(tool.readOnly)
        assertEquals("run_command(command: string, timeout_seconds?: integer)", tool.signature())
    }
}
