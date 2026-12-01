package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.agent.ChatItem.ToolCall
import com.barelyhuman.kamal.agent.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolSummaryTest {
    private var id = 0L
    private fun call(name: String, summary: String = "", status: ToolStatus = ToolStatus.Done) = ToolCall(id++, name, summary, status)

    @Test fun `mixed run reads naturally`() {
        val calls = listOf(call("read_file", "path=a.kt"), call("read_file", "path=b.kt"), call("edit_file", "path=a.kt, old=x, new=y"))
        assertEquals("Read 2 files · edited 1", toolSummary(calls))
    }

    @Test fun `singular and plural`() {
        assertEquals("Read 1 file", toolSummary(listOf(call("read_file"))))
        assertEquals("Listed 1 folder", toolSummary(listOf(call("list_dir"))))
        assertEquals("Searched 2 times", toolSummary(listOf(call("grep"), call("grep"))))
        assertEquals("Ran 1 command", toolSummary(listOf(call("run_command"))))
        assertEquals("Ran 3 commands", toolSummary(List(3) { call("run_command") }))
        assertEquals("1 tool call", toolSummary(listOf(call("mystery"))))
        assertEquals("2 tool calls", toolSummary(listOf(call("a"), call("b"))))
    }

    @Test fun `edit and write count together and notes collapse`() {
        assertEquals("Edited 2 · updated notes", toolSummary(listOf(call("write_file"), call("edit_file"), call("remember"), call("forget"))))
    }

    @Test fun `parts keep order of first appearance`() {
        assertEquals("Ran 2 commands · read 1 file", toolSummary(listOf(call("run_command"), call("read_file"), call("run_command"))))
    }

    @Test fun `failures are appended`() {
        val calls = listOf(call("read_file"), call("run_command", status = ToolStatus.Error), call("run_command", status = ToolStatus.Error))
        assertEquals("Read 1 file · ran 2 commands · 2 failed", toolSummary(calls))
    }

    @Test fun `empty is empty`() = assertEquals("", toolSummary(emptyList()))

    @Test fun `rows use basenames and tense`() {
        assertEquals("Reading Main.kt", describeTool(call("read_file", "path=src/app/Main.kt", ToolStatus.Running)))
        assertEquals("Read Main.kt", describeTool(call("read_file", "path=src/app/Main.kt")))
        assertEquals("Listed app", describeTool(call("list_dir", "path=src/app/")))
        assertEquals("Searched \"TODO\"", describeTool(call("grep", "pattern=TODO, path=src")))
        assertEquals("Searching \"a, b\"", describeTool(call("grep", "pattern=a, b, path=src", ToolStatus.Running)))
        assertEquals("Editing x.txt", describeTool(call("edit_file", "path=/w/x.txt, old=a, new=b", ToolStatus.Running)))
        assertEquals("Edited x.txt", describeTool(call("edit_file", "path=/w/x.txt, old=a, new=b")))
        assertEquals("Writing x.txt", describeTool(call("write_file", "path=x.txt, content=hi", ToolStatus.Running)))
        assertEquals("Wrote x.txt", describeTool(call("write_file", "path=x.txt, content=hi")))
        assertEquals("Ran ls -la", describeTool(call("run_command", "command=ls -la")))
        assertEquals("Running ls -la", describeTool(call("run_command", "command=ls -la", ToolStatus.Running)))
        assertEquals("Saving note", describeTool(call("remember", "note=x", ToolStatus.Running)))
        assertEquals("Removed note", describeTool(call("forget", "note=x")))
        assertEquals("mystery", describeTool(call("mystery", "a=b")))
    }

    @Test fun `missing arguments fall back to the bare verb`() {
        assertEquals("Read", describeTool(call("read_file", "")))
        assertEquals("Reading", describeTool(call("read_file", "", ToolStatus.Running)))
    }
}
