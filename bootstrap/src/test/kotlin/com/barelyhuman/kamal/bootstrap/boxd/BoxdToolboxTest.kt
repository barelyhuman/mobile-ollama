package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.agent.Args
import com.barelyhuman.kamal.agent.Tool
import com.barelyhuman.kamal.agent.ToolException
import com.barelyhuman.kamal.agent.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Implements exec by really running `/bin/sh -c <command>` locally (boxd runs exec commands with /bin/sh, which is dash on Ubuntu, not bash), so the tools meet real shell behavior. */
class FakeExecBoxdApi : BoxdApi {
    var error: Exception? = null
    val commands = mutableListOf<String>()
    var started: CompletableDeferred<Unit>? = null
    /** Stands in for the secrets in the exec environment of a real machine. */
    val env = mutableMapOf("BOXD_SECRET_TOKEN" to "bxds_supersecret")

    override suspend fun whoami() = "usr"
    override suspend fun regions() = BoxdRegion.DEFAULTS
    override suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine = error("unused")
    override suspend fun machine(id: String): BoxdMachine = error("unused")
    override suspend fun clearDeleteAfter(id: String) {}
    override suspend fun destroyMachine(id: String) {}
    override suspend fun exec(id: String, command: String): BoxdExec {
        error?.let { throw it }
        commands += command
        started?.complete(Unit)
        return withContext(Dispatchers.IO) {
            val p = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true)
                .also { it.environment().putAll(env) }
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start()
            val out = p.inputStream.readBytes()
            BoxdExec(String(out, Charsets.UTF_8), p.waitFor())
        }
    }
}

class BoxdToolboxTest {
    private lateinit var base: File
    private lateinit var api: FakeExecBoxdApi
    private lateinit var tools: Map<String, Tool>
    private val folder get() = File(base, "ws/t1")

    @Before fun setUp() {
        base = Files.createTempDirectory("boxdtb").toFile().canonicalFile
        api = FakeExecBoxdApi()
        tools = runBlocking { BoxdToolbox(api, "vm_1", File(base, "ws").path, "t1").tools() }.associateBy { it.name }
    }

    @After fun tearDown() { base.deleteRecursively() }

    private fun call(tool: String, vararg kv: Pair<String, Any>): ToolResult =
        runBlocking { tools.getValue(tool).execute(Args(mapOf(*kv))) }

    private fun fails(tool: String, vararg kv: Pair<String, Any>): String =
        try { call(tool, *kv); fail("expected ToolException"); "" } catch (e: ToolException) { e.message!! }

    @Test fun toolNamesAndReadOnlyFlagsMatchThePhone() {
        assertEquals(setOf("read_file", "list_dir", "grep", "write_file", "edit_file", "run_command"), tools.keys)
        assertTrue(tools.getValue("read_file").readOnly && tools.getValue("list_dir").readOnly && tools.getValue("grep").readOnly)
        assertFalse(tools.getValue("write_file").readOnly || tools.getValue("edit_file").readOnly || tools.getValue("run_command").readOnly)
    }

    @Test fun writeReadRoundTrip() {
        assertEquals("wrote 12 bytes to a.txt", call("write_file", "path" to "a.txt", "content" to "hello\nworld\n").output.replace("wrote 12", "wrote 12"))
        assertEquals("hello\nworld\n", File(folder, "a.txt").readText())
        val r = call("read_file", "path" to "a.txt").output
        assertEquals("     1\thello\n     2\tworld", r)
    }

    @Test fun quotingTorture() {
        val nasty = listOf(
            "it's \"quoted\" \$HOME `id` \$(id) \\n \\\\ !! ; & | > <\n",
            "line1\n\nline3 with trailing spaces   \n\ttabbed\n",
            "unicode: héllo 世界 🎉\n",
            "EOF\nEOF\n'EOF'\n@@RES outside\n@@DATA\n",
            "no trailing newline",
            "- - -\r\ncrlf\r\n",
        )
        for ((i, s) in nasty.withIndex()) {
            val p = "dir/n$i.txt"
            call("write_file", "path" to p, "content" to s)
            assertEquals(s, File(folder, p).readText())
            call("read_file", "path" to p)
        }
    }

    @Test fun editIdenticalIsRejectedButRealEditWorks() {
        call("write_file", "path" to "e.txt", "content" to "a 'b' \$c\nsecond\n")
        call("read_file", "path" to "e.txt")
        val out = call("edit_file", "path" to "e.txt", "old_string" to "'b' \$c", "new_string" to "\"x\" `y`").output
        assertTrue(out, out.startsWith("edited e.txt (1 replacement)"))
        assertEquals("a \"x\" `y`\nsecond\n", File(folder, "e.txt").readText())
        assertTrue(fails("edit_file", "path" to "e.txt", "old_string" to "zzz", "new_string" to "q").contains("not found"))
    }

    @Test fun editRequiresReadAndUniqueMatch() {
        call("write_file", "path" to "u.txt", "content" to "x\nx\n")
        // written by us, so it counts as read
        assertTrue(fails("edit_file", "path" to "u.txt", "old_string" to "x", "new_string" to "y").contains("appears 2 times"))
        call("edit_file", "path" to "u.txt", "old_string" to "x", "new_string" to "y", "replace_all" to true)
        assertEquals("y\ny\n", File(folder, "u.txt").readText())
        folder.mkdirs(); File(folder, "pre.txt").writeText("old")
        assertTrue(fails("edit_file", "path" to "pre.txt", "old_string" to "old", "new_string" to "n").contains("read pre.txt with read_file"))
        assertTrue(fails("write_file", "path" to "pre.txt", "content" to "n").contains("Read it with read_file first"))
        call("read_file", "path" to "pre.txt")
        call("write_file", "path" to "pre.txt", "content" to "n")
        assertEquals("n", File(folder, "pre.txt").readText())
    }

    @Test fun emptyFileAndMissing() {
        call("write_file", "path" to "empty", "content" to "")
        assertEquals(0, File(folder, "empty").length())
        assertEquals("(empty file)", call("read_file", "path" to "empty").output)
        assertEquals("error: nope does not exist", fails("read_file", "path" to "nope"))
        call("write_file", "path" to "d/f", "content" to "1")
        assertTrue(fails("read_file", "path" to "d").contains("is a directory"))
        assertTrue(fails("write_file", "path" to "d", "content" to "1").contains("is a directory"))
    }

    @Test fun anEmptyWorkspaceSaysHowToGetFilesWhenSomethingIsMissing() {
        // A new boxd machine has none of the project's files, so the model asking for one gets told what to do.
        val path = "agent/src/main/kotlin/Tool.kt"
        for ((tool, args) in listOf(
            "read_file" to arrayOf("path" to path),
            "list_dir" to arrayOf("path" to "agent/src"),
            "grep" to arrayOf("pattern" to "x", "path" to "agent/src"),
            "edit_file" to arrayOf("path" to path, "old_string" to "a", "new_string" to "b"),
        )) {
            val msg = fails(tool, *args)
            assertTrue("$tool: $msg", msg.startsWith("error: ") && msg.contains("does not exist"))
            assertTrue("$tool should explain the empty workspace: $msg", msg.contains("workspace folder is empty") && msg.contains("git clone"))
        }
    }

    @Test fun theEmptyWorkspaceHintGoesAwayOnceThereAreFiles() {
        call("write_file", "path" to "readme.txt", "content" to "hi")
        val msg = fails("read_file", "path" to "agent/src/Tool.kt")
        assertEquals("error: agent/src/Tool.kt does not exist", msg)
        assertEquals("error: agent/src does not exist", fails("list_dir", "path" to "agent/src"))
    }

    @Test fun binaryRejectedAndBigFileRejected() {
        folder.mkdirs()
        File(folder, "bin").writeBytes(byteArrayOf(1, 2, 0, 3))
        assertTrue(fails("read_file", "path" to "bin").contains("binary"))
        File(folder, "big").writeBytes(ByteArray(1_000_001) { 'a'.code.toByte() })
        assertTrue(fails("read_file", "path" to "big").contains("larger than 1 MB"))
    }

    @Test fun pagingAndOffset() {
        call("write_file", "path" to "p.txt", "content" to (1..1000).joinToString("\n") { "line $it" })
        val first = call("read_file", "path" to "p.txt").output
        assertTrue(first, first.contains("use offset=") && first.startsWith("     1\tline 1"))
        assertTrue(fails("read_file", "path" to "p.txt", "offset" to 5000).contains("past the end"))
        val mid = call("read_file", "path" to "p.txt", "offset" to 500, "limit" to 2).output
        assertTrue(mid, mid.startsWith("   500\tline 500\n   501\tline 501"))
    }

    @Test fun largeWriteIsChunked() {
        val content = buildString { repeat(40_000) { append("line $it é\n") } } // ~ 500 KB, several chunks
        call("write_file", "path" to "big/out.txt", "content" to content)
        assertEquals(content, File(folder, "big/out.txt").readText())
        assertTrue(api.commands.all { it.length < 100_000 })
        assertTrue(api.commands.size > 3)
        assertTrue(File("/tmp").listFiles().orEmpty().none { it.name.startsWith("kamal-write-") })
    }

    @Test fun listDir() {
        call("write_file", "path" to "b.txt", "content" to "1")
        call("write_file", "path" to "sub/c.txt", "content" to "1")
        call("write_file", "path" to ".hidden", "content" to "1")
        assertEquals("sub/\n.hidden\nb.txt", call("list_dir", "path" to ".").output)
        assertEquals("c.txt", call("list_dir", "path" to "sub").output)
        assertEquals("sub/\n.hidden\nb.txt", call("list_dir").output)
        File(folder, "emptyd").mkdirs()
        assertEquals("(empty directory)", call("list_dir", "path" to "emptyd").output)
        assertTrue(fails("list_dir", "path" to "b.txt").contains("is a file"))
        assertTrue(fails("list_dir", "path" to "zz").contains("does not exist"))
    }

    @Test fun grepFindsAndHandlesBadRegex() {
        call("write_file", "path" to "src/a.kt", "content" to "fun total(x)\nval a = 1\n")
        call("write_file", "path" to "src/b.txt", "content" to "total(\n")
        call("write_file", "path" to ".git/x", "content" to "total(\n")
        val all = call("grep", "pattern" to "val a").output
        assertEquals("src/a.kt:2: val a = 1", all)
        val lit = call("grep", "pattern" to "total(").output
        assertTrue(lit, lit.startsWith("[invalid regex") && lit.contains("src/a.kt:1: fun total(x)") && lit.contains("src/b.txt:1: total("))
        assertFalse(lit.contains(".git"))
        assertEquals("src/b.txt:1: total(", call("grep", "pattern" to "total", "glob" to "*.txt").output)
        assertEquals("no matches", call("grep", "pattern" to "zzzzz").output)
        assertEquals("src/a.kt:2: val a = 1", call("grep", "pattern" to "val", "path" to "src/a.kt").output)
    }

    @Test fun pathEscapesRejected() {
        File(base, "secret.txt").writeText("s")
        folder.mkdirs()
        val outside = "error: '%s' is outside the workspace"
        for (p in listOf("../../secret.txt", "../secret.txt", base.path + "/secret.txt", "/etc/passwd", "a/../../../secret.txt")) {
            assertEquals(outside.format(p), fails("read_file", "path" to p))
            assertEquals(outside.format(p), fails("write_file", "path" to p, "content" to "x"))
            assertEquals(outside.format(p), fails("list_dir", "path" to p))
        }
        assertEquals("s", File(base, "secret.txt").readText())
        // symlinks pointing out, to a file and to a dir (also a dangling one)
        Files.createSymbolicLink(File(folder, "ln").toPath(), File(base, "secret.txt").toPath())
        Files.createSymbolicLink(File(folder, "dl").toPath(), base.toPath())
        Files.createSymbolicLink(File(folder, "dangling").toPath(), File(base, "newfile").toPath())
        assertTrue(fails("read_file", "path" to "ln").contains("outside the workspace"))
        assertTrue(fails("list_dir", "path" to "dl").contains("outside the workspace"))
        assertTrue(fails("write_file", "path" to "dl/x", "content" to "x").contains("outside the workspace"))
        assertTrue(fails("write_file", "path" to "dangling", "content" to "x").contains("outside the workspace"))
        assertFalse(File(base, "newfile").exists())
        // an inside-pointing symlink is fine
        Files.createSymbolicLink(File(folder, "ok").toPath(), File("secretless").toPath())
        call("write_file", "path" to "real.txt", "content" to "r")
        Files.createSymbolicLink(File(folder, "alias").toPath(), File("real.txt").toPath())
        assertTrue(call("read_file", "path" to "alias").output.contains("r"))
        assertTrue(fails("read_file", "path" to "").contains("empty"))
    }

    @Test fun pathWithQuotesAndSpaces() {
        val p = "we ird/it's \$x `y`.txt"
        call("write_file", "path" to p, "content" to "ok")
        assertEquals("ok", File(folder, p).readText())
        assertTrue(call("list_dir", "path" to "we ird").output.contains("it's"))
    }

    @Test fun runCommandBasicsAndExitCode() {
        assertEquals("hi\n[exit code 0]".replace("hi\n", "hi\n"), call("run_command", "command" to "echo hi").output)
        val bad = call("run_command", "command" to "echo oops >&2; exit 3")
        assertEquals("oops\n[exit code 3]", bad.output)
        assertFalse(bad.isError)
        assertEquals("[exit code 0]", call("run_command", "command" to "true").output)
        assertEquals(folder.path, call("run_command", "command" to "pwd").output.lineSequence().first())
        // fresh shell each time
        call("run_command", "command" to "cd /tmp; export FOO=1")
        assertEquals("[exit code 0]", call("run_command", "command" to "[ \"\$FOO\" = \"\" ] && [ \"\$PWD\" != /tmp ]").output)
    }

    @Test fun runCommandQuotingAndStdin() {
        val cmd = "printf '%s\\n' \"it's \$((1+2)) \\`x\\`\" 'é世界'; cat <<'EOF'\nheredoc \$HOME\nEOF\nread x; echo \"[\$x]\""
        val out = call("run_command", "command" to cmd).output
        assertEquals("it's 3 `x`\né世界\nheredoc \$HOME\n[]\n[exit code 0]".replace("[]\n[exit", "[]\n[exit"), out)
    }

    @Test fun runCommandSeesWrittenFiles() {
        call("write_file", "path" to "s.sh", "content" to "echo from script \$1\n")
        assertEquals("from script a\n[exit code 0]".replace("a\n[", "a\n["), call("run_command", "command" to "bash s.sh a").output)
    }

    @Test fun bigOutputTruncatedKeepingHeadAndTail() {
        val out = call("run_command", "command" to "seq 1 300000; echo THE_END; exit 2").output
        assertTrue(out.length < 8_000)
        assertTrue(out, out.startsWith("1\n2\n"))
        assertTrue(out, out.contains("omitted"))
        assertTrue(out, out.endsWith("THE_END\n[exit code 2]"))
        val mid = call("run_command", "command" to "seq 1 3000").output // ~16 KB, below the raw cap, above the char cap
        assertTrue(mid.contains("characters omitted") && mid.endsWith("3000\n[exit code 0]"))
    }

    @Test fun timeoutKillsTheCommand() {
        val t0 = System.nanoTime()
        val r = call("run_command", "command" to "sleep 30; echo late", "timeout_seconds" to 1)
        assertTrue((System.nanoTime() - t0) / 1e9 < 15)
        assertTrue(r.isError)
        assertEquals("[timed out after 1 seconds; the command was killed]", r.output)
    }

    @Test fun emptyAndHugeCommandsRejected() {
        assertEquals("error: command is empty", fails("run_command", "command" to "  "))
        assertTrue(fails("run_command", "command" to "echo " + "a".repeat(100_000)).contains("too long"))
    }

    @Test fun boxdErrorsBecomeReadableMessages() {
        val cases = mapOf(
            BoxdStatus.UNAUTHENTICATED to "API key",
            BoxdStatus.NOT_FOUND to "no longer exists",
            BoxdStatus.UNAVAILABLE to "unavailable",
            BoxdStatus.PERMISSION_DENIED to "denied",
            BoxdStatus.INTERNAL to "boxd request failed",
        )
        for ((code, needle) in cases) {
            api.error = BoxdException("boom", code)
            for (m in listOf(fails("read_file", "path" to "a"), fails("run_command", "command" to "ls"))) {
                assertTrue("$code: $m", m.startsWith("error: ") && m.contains(needle))
            }
        }
        api.error = java.io.IOException("reset")
        assertTrue(fails("list_dir").contains("could not reach boxd"))
    }

    @Test fun cancellationPropagates() = runBlocking {
        api.started = CompletableDeferred()
        val job = launch { call2("run_command", "command" to "sleep 20") }
        api.started!!.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    private suspend fun call2(tool: String, vararg kv: Pair<String, Any>) = tools.getValue(tool).execute(Args(mapOf(*kv)))

    @Test fun cancellationExceptionIsNotWrapped() {
        api.error = CancellationException("stop")
        try { call("read_file", "path" to "a"); fail() } catch (e: CancellationException) { /* expected */ }
    }

    @Test fun unexpectedReplyIsExplained() {
        val weird = object : BoxdApi by api {
            override suspend fun exec(id: String, command: String) = BoxdExec("bash: command not found", 127)
        }
        val t = runBlocking { BoxdToolbox(weird, "vm", "/x", "t").tools() }.first { it.name == "list_dir" }
        try { runBlocking { t.execute(Args(emptyMap())) }; fail() } catch (e: ToolException) {
            assertTrue(e.message!!, e.message!!.contains("exit code 127"))
        }
    }

    // ---- review fixes ----

    @Test fun newlineTrailingPathsCannotEscape() {
        File(base, "secret.txt").writeText("s")
        folder.mkdirs()
        for (p in listOf("..\n", "a/..\n", ".\n", "../\n", "x\r", "../secret.txt\n")) {
            for (t in listOf("read_file" to arrayOf("path" to p), "list_dir" to arrayOf("path" to p), "write_file" to arrayOf("path" to p, "content" to "x"))) {
                val m = fails(t.first, *t.second)
                assertTrue("${t.first} ${p.replace("\n", "\\n")}: $m", m.startsWith("error: ") && (m.contains("newline") || m.contains("outside")))
            }
        }
        assertEquals(setOf("secret.txt", "ws"), base.list()!!.toSet())
    }

    @Test fun exitCodes124And137FromTheCommandAreNotTimeouts() {
        for (code in listOf(124, 137)) {
            val r = call("run_command", "command" to "echo x; exit $code")
            assertFalse(r.isError)
            assertEquals("x\n[exit code $code]", r.output)
        }
    }

    @Test fun commandsRunWithAScrubbedEnvironment() {
        api.env["ANOTHER_KEY"] = "bxds_other"
        val out = call("run_command", "command" to "env").output
        assertFalse(out, out.contains("supersecret") || out.contains("BOXD_") || out.contains("bxds_"))
        assertTrue(out, out.contains("HOME=${folder.path}") && out.contains("PATH="))
        assertEquals("ok\n[exit code 0]", call("run_command", "command" to "git --version >/dev/null && python3 -c 'print(\"ok\")'").output)
    }

    private fun scripted(reply: String, code: Int = 0): BoxdToolbox {
        val a = object : BoxdApi by api { override suspend fun exec(id: String, command: String) = BoxdExec(reply, code) }
        return BoxdToolbox(a, "vm", "/x", "t")
    }

    @Test fun corruptOrCutOffRepliesBecomeToolExceptions() {
        for (reply in listOf(
            "@@PATH ${java.util.Base64.getEncoder().encodeToString("/x/t/a".toByteArray())}\n@@RES ok\n@@DATA\n!!!not base64!!!\n@@END\n",
            "@@RES ok\n@@DATA\nQUJD", // cut off: no end marker
            "garbage",
        )) {
            val t = runBlocking { scripted(reply).tools() }.first { it.name == "read_file" }
            try { runBlocking { t.execute(Args(mapOf("path" to "a"))) }; fail(reply) } catch (e: ToolException) {
                assertTrue(e.message!!, e.message!!.startsWith("error: unexpected reply from the machine"))
            }
        }
    }

    @Test fun writesAreAtomicKeepModeAndLeaveNoTempFiles() {
        folder.mkdirs()
        val f = File(folder, "run.sh").apply { writeText("old"); setExecutable(true) }
        call("read_file", "path" to "run.sh")
        call("write_file", "path" to "run.sh", "content" to "new")
        assertEquals("new", f.readText())
        assertTrue(f.canExecute())
        call("write_file", "path" to "fresh.txt", "content" to "x")
        call("write_file", "path" to "big.txt", "content" to "y".repeat(200_000))
        call("edit_file", "path" to "fresh.txt", "old_string" to "x", "new_string" to "z")
        assertEquals(setOf("run.sh", "fresh.txt", "big.txt"), folder.list()!!.toSet())
        val fresh = File(folder, "fresh.txt")
        assertTrue(fresh.canRead() && fresh.canWrite() && !fresh.canExecute())
    }

    @Test fun failedWriteLeavesOriginalIntact() {
        call("write_file", "path" to "keep.txt", "content" to "orig")
        call("read_file", "path" to "keep.txt")
        // a part's decode failing cannot happen via the tool, so make the target directory unwritable instead
        if (System.getProperty("user.name") == "root") return
        folder.setWritable(false)
        try {
            assertTrue(fails("write_file", "path" to "keep.txt", "content" to "new").contains("could not write"))
        } finally { folder.setWritable(true) }
        assertEquals("orig", File(folder, "keep.txt").readText())
    }

    @Test fun fifoIsNotReadAndHangs() {
        folder.mkdirs()
        ProcessBuilder("mkfifo", File(folder, "pipe").path).start().waitFor()
        assertTrue(fails("read_file", "path" to "pipe").contains("not a regular file"))
    }

    @Test fun grepSearchesAHiddenStartDirButSkipsHiddenChildren() {
        call("write_file", "path" to ".cfg/a.txt", "content" to "needle\n")
        call("write_file", "path" to ".cfg/.inner/b.txt", "content" to "needle\n")
        call("write_file", "path" to "top.txt", "content" to "needle\n")
        assertEquals(".cfg/a.txt:1: needle", call("grep", "pattern" to "needle", "path" to ".cfg").output)
        assertEquals("top.txt:1: needle", call("grep", "pattern" to "needle").output)
    }

    @Test fun unreadableDirectoryIsAnErrorNotEmpty() {
        if (System.getProperty("user.name") == "root") return
        call("write_file", "path" to "locked/x", "content" to "1")
        File(folder, "locked").setReadable(false)
        try {
            assertTrue(fails("list_dir", "path" to "locked").contains("could not be listed"))
        } finally { File(folder, "locked").setReadable(true) }
    }
}
