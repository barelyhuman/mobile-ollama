package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileToolsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ws by lazy { Workspace(tmp.newFolder("ws")) }
    private val tools by lazy { fileTools(ws).associateBy { it.name } }

    private fun file(path: String, content: String) = File(ws.root, path).apply { parentFile.mkdirs(); writeText(content) }

    private suspend fun run(tool: String, vararg args: Pair<String, Any>): ToolResult {
        val t = tools.getValue(tool)
        val raw = buildJsonObject { args.forEach { (k, v) -> if (v is Boolean) put(k, v) else if (v is Int) put(k, v) else put(k, v as String) } }
        val ok = validateArgs(t, raw) as ArgsResult.Ok
        return try { t.execute(ok.args) } catch (e: ToolException) { ToolResult(e.message!!, true) }
    }

    @Test fun `read_file numbers lines and pages`() = runTest {
        file("a.txt", (1..5).joinToString("\n") { "line$it" })
        assertEquals("     1\tline1\n     2\tline2\n[showing lines 1-2 of 5; use offset=3 to continue]", run("read_file", "path" to "a.txt", "limit" to 2).output)
        assertTrue(run("read_file", "path" to "a.txt", "offset" to 5).output.endsWith("line5"))
        assertTrue(run("read_file", "path" to "a.txt", "offset" to 9).isError)
    }

    @Test fun `read_file rejects directories, binaries and missing files`() = runTest {
        File(ws.root, "d").mkdirs()
        File(ws.root, "b.bin").writeBytes(byteArrayOf(1, 0, 2))
        assertTrue(run("read_file", "path" to "d").output.contains("list_dir"))
        assertTrue(run("read_file", "path" to "b.bin").output.contains("binary"))
        assertTrue(run("read_file", "path" to "nope").output.contains("does not exist"))
    }

    @Test fun `list_dir sorts directories first`() = runTest {
        file("z.txt", ""); file("a/inner.txt", ""); file("b.txt", "")
        assertEquals("a/\nb.txt\nz.txt", run("list_dir").output)
    }

    @Test fun `edit_file requires a prior read`() = runTest {
        file("a.txt", "hello")
        val r = run("edit_file", "path" to "a.txt", "old_string" to "hello", "new_string" to "bye")
        assertTrue(r.output, r.isError && r.output.contains("read_file"))
        assertEquals("hello", File(ws.root, "a.txt").readText())
    }

    @Test fun `edit_file replaces once and reports a diff`() = runTest {
        file("a.txt", "one two")
        run("read_file", "path" to "a.txt")
        val r = run("edit_file", "path" to "a.txt", "old_string" to "two", "new_string" to "three")
        assertFalse(r.output, r.isError)
        assertTrue(r.output.contains("- two") && r.output.contains("+ three"))
        assertEquals("one three", File(ws.root, "a.txt").readText())
    }

    @Test fun `edit_file refuses ambiguous matches unless replace_all`() = runTest {
        file("a.txt", "x x x")
        run("read_file", "path" to "a.txt")
        val ambiguous = run("edit_file", "path" to "a.txt", "old_string" to "x", "new_string" to "y")
        assertTrue(ambiguous.output, ambiguous.isError && ambiguous.output.contains("3 times"))
        assertEquals("x x x", File(ws.root, "a.txt").readText())
        run("edit_file", "path" to "a.txt", "old_string" to "x", "new_string" to "y", "replace_all" to true)
        assertEquals("y y y", File(ws.root, "a.txt").readText())
    }

    @Test fun `edit_file errors are specific`() = runTest {
        file("a.txt", "abc")
        run("read_file", "path" to "a.txt")
        assertTrue(run("edit_file", "path" to "a.txt", "old_string" to "zzz", "new_string" to "q").output.contains("not found"))
        assertTrue(run("edit_file", "path" to "a.txt", "old_string" to "", "new_string" to "q").output.contains("empty"))
        assertTrue(run("edit_file", "path" to "a.txt", "old_string" to "a", "new_string" to "a").output.contains("identical"))
    }

    @Test fun `write_file creates new files but protects unread existing ones`() = runTest {
        assertFalse(run("write_file", "path" to "new/dir/f.txt", "content" to "hi").isError)
        assertEquals("hi", File(ws.root, "new/dir/f.txt").readText())
        file("old.txt", "keep")
        val r = run("write_file", "path" to "old.txt", "content" to "clobber")
        assertTrue(r.isError)
        assertEquals("keep", File(ws.root, "old.txt").readText())
        run("read_file", "path" to "old.txt")
        assertFalse(run("write_file", "path" to "old.txt", "content" to "ok").isError)
    }

    @Test fun `tools cannot escape the workspace`() = runTest {
        File(tmp.root, "secret.txt").writeText("s3cret")
        assertTrue(run("read_file", "path" to "../secret.txt").output.contains("outside the workspace"))
        assertTrue(run("write_file", "path" to "../pwn.txt", "content" to "x").isError)
        assertFalse(File(tmp.root, "pwn.txt").exists())
    }

    @Test fun `grep finds matches with glob, skips hidden dirs and reports no matches`() = runTest {
        file("src/a.kt", "fun foo() {}\nfun bar() {}")
        file("src/b.txt", "fun foo")
        file(".git/config", "fun foo")
        assertEquals("src/a.kt:1: fun foo() {}", run("grep", "pattern" to "foo", "glob" to "*.kt").output)
        assertEquals("src/a.kt:1: fun foo() {}\nsrc/b.txt:1: fun foo".lines().sorted(), run("grep", "pattern" to "foo").output.lines().sorted())
        assertEquals("no matches", run("grep", "pattern" to "zzz").output)
        assertTrue(run("grep", "pattern" to "(").output.contains("invalid regex"))
    }
}
