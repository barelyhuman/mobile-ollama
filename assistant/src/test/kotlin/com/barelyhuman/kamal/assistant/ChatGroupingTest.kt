package com.barelyhuman.kamal.assistant

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class ChatGroupingTest {
    private fun call(id: Long, status: ToolStatus = ToolStatus.Done) = ChatItem.ToolCall(id, "run_command", "", status)

    @Test fun `unbroken tool calls fold into one group and messages break them`() {
        val rows = groupItems(listOf(ChatItem.User(1, "go"), call(2), call(3, ToolStatus.Error), ChatItem.Assistant(4, "ok"), call(5)))
        assertEquals(4, rows.size)
        val g = rows[1] as ChatRow.ToolGroup
        assertEquals(2, g.calls.size)
        assertEquals(1, g.failed)
        assertEquals(2L, g.id)
        assertTrue(rows[3] is ChatRow.ToolGroup)
    }

    @Test fun `no items and only messages give no groups`() {
        assertEquals(0, groupItems(emptyList()).size)
        assertTrue(groupItems(listOf(ChatItem.User(1, "a"), ChatItem.Assistant(2, "b"))).none { it is ChatRow.ToolGroup })
    }

    @Test fun `a running call is counted and group ids are stable as calls are appended`() {
        val before = groupItems(listOf(call(7, ToolStatus.Running))).single() as ChatRow.ToolGroup
        val after = groupItems(listOf(call(7), call(8, ToolStatus.Running))).single() as ChatRow.ToolGroup
        assertEquals(1, before.running)
        assertEquals(1, after.running)
        assertEquals(before.id, after.id) // the folded/open state is keyed by this id
    }

    @Test fun `a saved transcript folds the same way as a live chat`() {
        var next = 0L
        val msgs = listOf(
            Message.user("go"),
            Message.assistant("", listOf(ToolCall(FunctionCall("list_dir", kotlinx.serialization.json.JsonObject(emptyMap()))))),
            Message.tool("list_dir", "a.txt"),
            Message.assistant("done"),
        )
        val rows = groupItems(rebuildItems(msgs) { next++ })
        assertEquals(listOf(false, true, false), rows.map { it is ChatRow.ToolGroup })
    }
}
