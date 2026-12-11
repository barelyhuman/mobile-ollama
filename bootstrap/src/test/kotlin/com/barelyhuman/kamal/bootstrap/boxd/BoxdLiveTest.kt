package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.agent.Args
import com.barelyhuman.kamal.agent.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real tools through boxd's real exec path (`boxd machine exec`, the same Exec call the app makes) on a
 * machine you name. Skipped unless BOXD_LIVE_VM is set, so CI never needs boxd:
 *
 *     BOXD_LIVE_VM=my-machine ./gradlew :bootstrap:test --tests '*BoxdLiveTest*'
 *
 * It exists because boxd runs exec commands with /bin/sh (dash), which a local `bash -c` fake does not show.
 */
class BoxdLiveTest {
    private val vm = System.getenv("BOXD_LIVE_VM")

    private class CliApi(private val vm: String) : BoxdApi {
        override suspend fun whoami() = "live"
        override suspend fun regions() = BoxdRegion.DEFAULTS
        override suspend fun createMachine(name: String, size: BoxdSize, deleteAfterSecs: Long?): BoxdMachine = error("unused")
        override suspend fun machine(id: String): BoxdMachine = error("unused")
        override suspend fun clearDeleteAfter(id: String) {}
        override suspend fun destroyMachine(id: String) {}
        override suspend fun exec(id: String, command: String): BoxdExec = withContext(Dispatchers.IO) {
            val p = ProcessBuilder("boxd", "machine", "exec", vm, "--json", "--", command).redirectErrorStream(true).start()
            val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
            p.waitFor()
            val o = Json.parseToJsonElement(text.substringAfter('{').let { "{$it" }.trim()).jsonObject
            BoxdExec(o["output"]!!.jsonPrimitive.content, o["exit_code"]!!.jsonPrimitive.int)
        }
    }

    private fun tool(tools: List<Tool>, name: String) = tools.first { it.name == name }
    private suspend fun Tool.run(vararg kv: Pair<String, Any>) = execute(Args(mapOf(*kv)))

    @Test fun `the file tools and run_command work on a real boxd machine`() = runBlocking {
        assumeTrue("set BOXD_LIVE_VM to a machine name to run this", !vm.isNullOrBlank())
        val thread = "live-" + System.currentTimeMillis()
        val tools = BoxdToolbox(CliApi(vm!!), vm, "/tmp/kamal-live", thread).tools()
        try {
            tool(tools, "write_file").run("path" to "notes/a.txt", "content" to "one\ntwo \"quoted\" it's \$HOME `x`\nthree\n")
            val read = tool(tools, "read_file").run("path" to "notes/a.txt")
            assertTrue(read.output, !read.isError && read.output.contains("two \"quoted\" it's \$HOME `x`"))
            assertTrue(tool(tools, "read_file").run("path" to "notes/a.txt", "offset" to 3).output.contains("three"))
            assertTrue(tool(tools, "list_dir").run("path" to "notes").output.contains("a.txt"))
            assertTrue(tool(tools, "grep").run("pattern" to "quoted").output.contains("a.txt"))
            tool(tools, "edit_file").run("path" to "notes/a.txt", "old_string" to "one", "new_string" to "uno")
            assertTrue(tool(tools, "read_file").run("path" to "notes/a.txt").output.contains("uno"))
            val cmd = tool(tools, "run_command").run("command" to "cat notes/a.txt | wc -l; echo done")
            assertTrue(cmd.output, cmd.output.contains("3") && cmd.output.contains("done"))
            val missing = runCatching { tool(tools, "read_file").run("path" to "nope.txt") }
            assertTrue("a missing file is a readable error, not a crash", missing.isFailure && missing.exceptionOrNull()!!.message!!.startsWith("error:"))
            val escape = runCatching { tool(tools, "read_file").run("path" to "../../etc/passwd") }
            assertTrue(escape.exceptionOrNull()?.message.orEmpty(), escape.exceptionOrNull()?.message!!.contains("outside the workspace"))
        } finally {
            CliApi(vm!!).exec(vm, "rm -rf /tmp/kamal-live/$thread")
        }
        assertEquals(6, tools.size)
    }

    @Test fun `a new empty workspace tells the model how to get the project files`() = runBlocking {
        assumeTrue("set BOXD_LIVE_VM to a machine name to run this", !vm.isNullOrBlank())
        val thread = "live-empty-" + System.currentTimeMillis()
        val tools = BoxdToolbox(CliApi(vm!!), vm, "/tmp/kamal-live", thread).tools()
        try {
            val e = runCatching { tool(tools, "read_file").run("path" to "agent/src/main/kotlin/com/barelyhuman/kamal/agent/Tool.kt") }.exceptionOrNull()
            assertTrue(e?.message.orEmpty(), e?.message!!.startsWith("error: agent/src/main/kotlin/com/barelyhuman/kamal/agent/Tool.kt does not exist"))
            assertTrue(e.message!!.contains("git clone"))
            // git really is there to do it
            assertTrue(tool(tools, "run_command").run("command" to "git --version").output.contains("git version"))
        } finally {
            CliApi(vm!!).exec(vm, "rm -rf /tmp/kamal-live/$thread")
        }
    }
}
