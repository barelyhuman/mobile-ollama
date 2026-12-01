package com.barelyhuman.kamal.agent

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

    @Test fun `read_file pages long lines by size and keeps its continue footer under the loop cap`() = runTest {
        file("wide.txt", (1..400).joinToString("\n") { "x".repeat(100) + it })
        val r = run("read_file", "path" to "wide.txt").output
        assertTrue(r.length.toString(), r.length < AgentConfig("").maxToolOutputChars)
        val footer = Regex("\\[showing lines 1-(\\d+) of 400; use offset=(\\d+) to continue]$").find(r)
        assertTrue(r.takeLast(120), footer != null)
        val last = footer!!.groupValues[1].toInt()
        assertTrue(r.lines()[last - 1], r.lines()[last - 1].endsWith("x" + last)) // ends on a whole line
        assertEquals(last + 1, footer.groupValues[2].toInt())
        // Continuing from the footer picks up the next line.
        assertTrue(run("read_file", "path" to "wide.txt", "offset" to last + 1).output.startsWith("%6d\t".format(last + 1)))
    }

    @Test fun `read_file shows the start of a single line longer than the budget`() = runTest {
        file("min.js", "a".repeat(20_000) + "\nshort")
        val r = run("read_file", "path" to "min.js").output
        assertTrue(r.length.toString(), r.length < AgentConfig("").maxToolOutputChars)
        assertTrue(r, r.contains("[line cut at") && r.endsWith("use offset=2 to continue]"))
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
        assertEquals("no matches (searched 2 files)", run("grep", "pattern" to "zzz").output)
    }

    @Test fun `grep searches an invalid regex as literal text and says so`() = runTest {
        file("shop.py", "print(total(100, 20))\n")
        file("other.py", "subtotal = 1\n")
        val r = run("grep", "pattern" to "total(")
        assertFalse(r.output, r.isError)
        assertTrue(r.output, r.output.startsWith("[invalid regex"))
        assertTrue(r.output, r.output.endsWith("shop.py:1: print(total(100, 20))"))
        assertFalse(r.output, r.output.contains("other.py"))
        assertTrue(run("grep", "pattern" to "(").output.contains("invalid regex"))
    }

    @Test fun `grep globs follow shell conventions`() = runTest {
        file("a.py", "target"); file("src/b.py", "target"); file("src/deep/c.py", "target"); file("src/d.kt", "target")
        suspend fun hits(glob: String) = run("grep", "pattern" to "target", "glob" to glob).output.lines().map { it.substringBefore(":") }.sorted()
        assertEquals(listOf("a.py", "src/b.py", "src/d.kt", "src/deep/c.py"), hits("**/*"))
        assertEquals(listOf("a.py", "src/b.py", "src/deep/c.py"), hits("**/*.py"))
        assertEquals(listOf("a.py", "src/b.py", "src/deep/c.py"), hits("*.py"))
        assertEquals(listOf("src/b.py", "src/deep/c.py"), hits("src/**/*.py"))
        assertEquals(listOf("src/b.py"), hits("src/*.py"))
    }

    @Test fun `grep says when no files were searched`() = runTest {
        file("a.py", "x")
        val r = run("grep", "pattern" to "x", "glob" to "*.rs")
        assertTrue(r.output, r.output.startsWith("no matches: no files were searched"))
    }

    @Test fun `edit_file matches a multi-line LF old_string in a CRLF file and keeps CRLF`() = runTest {
        file("c.ini", "[a]\r\nx = 1\r\n[b]\r\nx = 1\r\n")
        // What the model sees has no \r at all.
        assertTrue(run("read_file", "path" to "c.ini").output.none { it == '\r' })
        val r = run("edit_file", "path" to "c.ini", "old_string" to "[b]\nx = 1", "new_string" to "[b]\nx = 2\ny = 3")
        assertFalse(r.output, r.isError)
        assertTrue(r.output, r.output.contains("CRLF") && r.output.none { it == '\r' })
        assertEquals("[a]\r\nx = 1\r\n[b]\r\nx = 2\r\ny = 3\r\n", File(ws.root, "c.ini").readText())
    }

    @Test fun `edit_file strips a pasted read_file line-number gutter`() = runTest {
        file("m.py", "def f():\n    return 1\n\n\ndef g():\n    return 1\n")
        val shown = run("read_file", "path" to "m.py").output.lines()
        val old = shown.subList(4, 6).joinToString("\n")
        assertEquals("     5\tdef g():\n     6\t    return 1", old)
        val r = run("edit_file", "path" to "m.py", "old_string" to old, "new_string" to old.replace("return 1", "return 2"))
        assertFalse(r.output, r.isError)
        assertTrue(r.output, r.output.contains("line numbers"))
        assertEquals("def f():\n    return 1\n\n\ndef g():\n    return 2\n", File(ws.root, "m.py").readText())
    }

    @Test fun `edit_file leaves digit-tab text alone when it really is in the file`() = runTest {
        file("t.tsv", "1\tone\n2\ttwo\n")
        run("read_file", "path" to "t.tsv")
        run("edit_file", "path" to "t.tsv", "old_string" to "2\ttwo", "new_string" to "2\tdeux")
        assertEquals("1\tone\n2\tdeux\n", File(ws.root, "t.tsv").readText())
        // Gutter-like text that is not in the file, even stripped, is still "not found".
        assertTrue(run("edit_file", "path" to "t.tsv", "old_string" to "     9\tnine", "new_string" to "x").output.contains("not found"))
    }

    @Test fun `not-found edit shows the same text with its real indentation`() = runTest {
        file("k.py", "class K:\n\tdef run(self):\n\t\treturn 1\n")
        run("read_file", "path" to "k.py")
        val r = run("edit_file", "path" to "k.py", "old_string" to "    def run(self):\n        return 1", "new_string" to "    def run(self):\n        return 2")
        assertTrue(r.isError)
        assertTrue(r.output, r.output.contains("[line 2]\n\tdef run(self):\n\t\treturn 1"))
        // Nothing similar: the plain error, no empty hint.
        val none = run("edit_file", "path" to "k.py", "old_string" to "zzz", "new_string" to "q")
        assertTrue(none.output, none.output.endsWith("whitespace must match exactly"))
    }

    @Test fun `ambiguous edit error shows each match with its context`() = runTest {
        file("n.py", "class A:\n    def name(self):\n        return 1\n\n\nclass B:\n    def name(self):\n        return 1\n")
        run("read_file", "path" to "n.py")
        val r = run("edit_file", "path" to "n.py", "old_string" to "return 1", "new_string" to "return 2")
        assertTrue(r.isError)
        assertTrue(r.output, r.output.contains("[line 3]\nclass A:\n    def name(self):\n        return 1"))
        assertTrue(r.output, r.output.contains("[line 8]\nclass B:\n    def name(self):\n        return 1") && r.output.contains("Do NOT set replace_all"))
    }
}
