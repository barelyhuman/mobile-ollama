package com.barelyhuman.kamal.agent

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
}
