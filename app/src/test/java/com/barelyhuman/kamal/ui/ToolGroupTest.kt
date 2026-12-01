package com.barelyhuman.kamal.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.barelyhuman.kamal.agent.ChatItem.ToolCall
import com.barelyhuman.kamal.agent.ChatRow
import com.barelyhuman.kamal.agent.ToolStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp-xxhdpi")
class ToolGroupTest {
    @get:Rule val rule = createComposeRule()

    private fun call(id: Long, name: String, summary: String, status: ToolStatus = ToolStatus.Done, output: String? = "out $id") =
        ToolCall(id, name, summary, status, output)

    private val done = ChatRow.ToolGroup(
        listOf(
            call(1, "read_file", "path=src/Main.kt", output = "fun main() {}"),
            call(2, "run_command", "command=false", ToolStatus.Error, "error: exit 1"),
        ),
    )

    @Test fun `a finished group is a chip until opened`() {
        rule.setContent { KamalTheme(dark = false) { ToolGroup(done) } }
        rule.onNodeWithText("Read 1 file · ran 1 command · 1 failed").assertIsDisplayed()
        rule.onNodeWithText("Read Main.kt").assertDoesNotExist()
        rule.onNodeWithText("Read 1 file · ran 1 command · 1 failed").performClick()
        rule.onNodeWithText("Read Main.kt").assertIsDisplayed()
        rule.onNodeWithText("failed").assertIsDisplayed()
    }

    @Test fun `tapping a row shows its output and tapping the header folds back`() {
        rule.setContent { KamalTheme(dark = false) { ToolGroup(done) } }
        val summary = "Read 1 file · ran 1 command · 1 failed"
        rule.onNodeWithText(summary).performClick()
        rule.onNodeWithText("fun main() {}").assertDoesNotExist()
        rule.onNodeWithText("Read Main.kt").performClick()
        rule.onNodeWithText("fun main() {}").assertIsDisplayed()
        rule.onNodeWithText("Read Main.kt").performClick()
        rule.onNodeWithText("fun main() {}").assertDoesNotExist()
        rule.onNodeWithText(summary).performClick()
        rule.onNodeWithText("Read Main.kt").assertDoesNotExist()
    }

    @Test fun `a running group is an open card headed Working`() {
        val running = ChatRow.ToolGroup(listOf(call(5, "run_command", "command=ls", ToolStatus.Running, null)))
        rule.setContent { KamalTheme(dark = false) { ToolGroup(running) } }
        rule.onNodeWithText("Working…").assertIsDisplayed()
        rule.onNodeWithText("Running ls").assertIsDisplayed()
    }

    @Test fun `a group that finishes folds to the chip`() {
        var group by androidx.compose.runtime.mutableStateOf(
            ChatRow.ToolGroup(listOf(call(5, "write_file", "path=a.txt", ToolStatus.Running, null))),
        )
        rule.setContent { KamalTheme(dark = false) { ToolGroup(group) } }
        rule.onNodeWithText("Working…").assertIsDisplayed()
        group = ChatRow.ToolGroup(listOf(call(5, "write_file", "path=a.txt")))
        rule.waitForIdle()
        rule.onNodeWithText("Edited 1").assertIsDisplayed()
        rule.onNodeWithText("Working…").assertDoesNotExist()
    }

    @Test fun `bubbles and the approval card render their text`() {
        var allowed = false
        rule.setContent {
            KamalTheme(dark = true) {
                androidx.compose.foundation.layout.Column {
                    Bubble("hello `x` there\n```kotlin\nval a = 1\n```", mine = true)
                    Bubble("reply", mine = false)
                    ApprovalCard(PendingApproval("write_file", "+ new line"), onAllow = { allowed = true }, onDeny = {})
                }
            }
        }
        rule.onNodeWithText("reply").assertIsDisplayed()
        rule.onNodeWithText("val a = 1").assertIsDisplayed()
        rule.onNodeWithText("Allow write_file?").assertIsDisplayed()
        rule.onNodeWithText("Allow").performClick()
        assert(allowed)
    }
}
