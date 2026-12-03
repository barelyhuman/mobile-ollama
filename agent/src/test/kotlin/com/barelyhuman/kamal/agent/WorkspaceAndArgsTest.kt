package com.barelyhuman.kamal.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class WorkspaceAndArgsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun workspace() = Workspace(tmp.newFolder("ws"))

    private fun assertEscapes(ws: Workspace, path: String) {
        try { ws.resolve(path); fail("expected '$path' to be rejected") }
        catch (e: ToolException) { assertTrue(e.message, e.message!!.contains("outside the workspace")) }
    }

    @Test fun `paths inside the workspace resolve`() {
        val ws = workspace()
        assertEquals(File(ws.root, "a/b.txt"), ws.resolve("a/b.txt"))
        assertEquals(ws.root, ws.resolve("."))
        assertEquals(File(ws.root, "x"), ws.resolve("sub/../x"))
    }

    @Test fun `dotdot and absolute paths outside are rejected`() {
        val ws = workspace()
        assertEscapes(ws, "../secret.txt")
        assertEscapes(ws, "a/../../secret.txt")
        assertEscapes(ws, "/etc/passwd")
        assertEscapes(ws, tmp.root.path) // the parent folder, which merely shares a prefix
    }

    @Test fun `sibling folder with the same name prefix is outside`() {
        val ws = workspace()
        val sibling = tmp.newFolder("ws-evil")
        assertEscapes(ws, sibling.path)
    }

    @Test fun `symlink pointing outside is rejected`() {
        val ws = workspace()
        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(ws.root, "link").toPath(), outside.toPath())
        assertEscapes(ws, "link/file.txt")
        assertEscapes(ws, "link")
    }

    private val tool = object : Tool {
        override val name = "t"
        override val description = ""
        override val readOnly = true
        override val params = listOf(
            Param("path", ParamType.STRING, ""),
            Param("n", ParamType.INTEGER, "", required = false),
            Param("flag", ParamType.BOOLEAN, "", required = false),
        )
        override suspend fun execute(args: Args) = ToolResult("")
    }

    private fun ok(raw: kotlinx.serialization.json.JsonElement) = validateArgs(tool, raw) as ArgsResult.Ok

    @Test fun `arguments sent as a json string are decoded`() {
        val r = ok(JsonPrimitive("""{"path":"a.txt","n":3}"""))
        assertEquals("a.txt", r.args.string("path"))
        assertEquals(3, r.args.intOrNull("n"))
    }

    @Test fun `strings are coerced to integers and booleans, extra keys ignored`() {
        val r = ok(buildJsonObject { put("path", "a"); put("n", "7"); put("flag", "TRUE"); put("bogus", 1) })
        assertEquals(7, r.args.intOrNull("n"))
        assertTrue(r.args.boolean("flag"))
    }

    @Test fun `numbers are coerced to strings`() {
        assertEquals("42", ok(buildJsonObject { put("path", 42) }).args.string("path"))
    }

    @Test fun `missing required param explains the expected signature`() {
        val r = validateArgs(tool, buildJsonObject { put("n", 1) }) as ArgsResult.Invalid
        assertEquals("error: missing 'path'. Expected: t(path: string, n?: integer, flag?: boolean)", r.message)
    }

    @Test fun `common argument names from other harnesses are mapped to the declared ones`() {
        assertEquals("a.txt", ok(buildJsonObject { put("file_path", "a.txt") }).args.string("path"))
        val edit = EditFile(workspace())
        val r = validateArgs(edit, buildJsonObject { put("filename", "x"); put("old_str", "a"); put("new_str", "b") }) as ArgsResult.Ok
        assertEquals(listOf("x", "a", "b"), listOf(r.args.string("path"), r.args.string("old_string"), r.args.string("new_string")))
        // The normalized args (used for loop detection) carry the declared names.
        assertEquals(setOf("path", "old_string", "new_string"), r.normalized.keys)
    }

    @Test fun `aliases never override a declared argument and are not guessed between`() {
        assertEquals("real", ok(buildJsonObject { put("path", "real"); put("file_path", "alias") }).args.string("path"))
        val two = validateArgs(tool, buildJsonObject { put("file_path", "a"); put("filename", "b") })
        assertTrue(two is ArgsResult.Invalid)
    }

    @Test fun `bad types and shapes are invalid`() {
        assertTrue(validateArgs(tool, buildJsonObject { put("path", "a"); put("n", "abc") }) is ArgsResult.Invalid)
        assertTrue(validateArgs(tool, buildJsonObject { put("path", JsonArray(emptyList())) }) is ArgsResult.Invalid)
        assertTrue(validateArgs(tool, JsonPrimitive("not json")) is ArgsResult.Invalid)
        assertTrue(validateArgs(tool, JsonArray(emptyList())) is ArgsResult.Invalid)
    }
}
