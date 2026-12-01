package com.barelyhuman.kamal.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp-xxhdpi")
class ThreadRowTest {
    @get:Rule val rule = createComposeRule()

    private fun attention(s: ThreadStatus?) = s == ThreadStatus.NeedsApproval || s == ThreadStatus.NewReply

    @Test fun `title width is identical across every status`() {
        val statuses = listOf<ThreadStatus?>(null) + ThreadStatus.values().toList()
        rule.setContent {
            KamalTheme {
                Column {
                    statuses.forEachIndexed { i, s ->
                        // One state word everywhere, so any width difference could only come from the dot slot.
                        ThreadRow(
                            "Row$i " + "very long title ".repeat(12), "Running", null, attention(s),
                            held = false, dimmed = false, onClick = {}, onLongClick = {},
                        )
                    }
                }
            }
        }
        val bounds = statuses.indices.map { rule.onNodeWithText("Row$it", substring = true).getUnclippedBoundsInRoot() }
        bounds.forEach {
            assertEquals(bounds[0].left, it.left)
            assertEquals(bounds[0].right, it.right)
        }
    }

    @Test fun `a status change moves nothing`() {
        var status by mutableStateOf<ThreadStatus?>(null)
        rule.setContent {
            KamalTheme {
                ThreadRow(
                    "Fix the typo " + "in a very long title ".repeat(8), "Running", null, attention(status),
                    held = false, dimmed = false, onClick = {}, onLongClick = {},
                )
            }
        }
        val before = rule.onNodeWithText("Fix the typo", substring = true).getUnclippedBoundsInRoot()
        status = ThreadStatus.NeedsApproval
        rule.waitForIdle()
        assertEquals(before, rule.onNodeWithText("Fix the typo", substring = true).getUnclippedBoundsInRoot())
    }

    @Test fun `holding a row keeps the title where it was`() {
        var held by mutableStateOf(false)
        rule.setContent {
            KamalTheme { ThreadRow("Fix", "3h", null, false, held, false, {}, {}) }
        }
        val before = rule.onNodeWithText("Fix").getUnclippedBoundsInRoot()
        held = true
        rule.waitForIdle()
        assertEquals(before, rule.onNodeWithText("Fix").getUnclippedBoundsInRoot())
    }

    @Test fun `only attention statuses draw the dot`() {
        rule.setContent {
            KamalTheme {
                Column {
                    ThreadStatus.values().forEach { s ->
                        ThreadRow("T ${s.name}", threadStateText(s, 0), s.name, attention(s), false, false, {}, {})
                    }
                    ThreadRow("Plain", "3h", null, false, false, false, {}, {})
                }
            }
        }
        rule.onAllNodesWithTag("attention-dot", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test fun `status is spoken and the row is one node`() {
        rule.setContent {
            KamalTheme { ThreadRow("Fix", "Approve", "Needs your approval", true, false, false, {}, {}) }
        }
        rule.onNodeWithContentDescription("Status: Needs your approval").assertIsDisplayed()
        rule.onNodeWithText("Fix").assertIsDisplayed()
        rule.onNodeWithText("Approve").assertIsDisplayed()
    }

    @Test fun `click and long click report, and long click is labelled Options`() {
        var clicks = 0
        var longs = 0
        rule.setContent {
            KamalTheme { ThreadRow("Fix", "3h", null, false, false, false, { clicks++ }, { longs++ }) }
        }
        rule.onNodeWithText("Fix").performClick()
        rule.onNodeWithText("Fix").performTouchInput { longClick() }
        assertEquals(1, clicks)
        assertEquals(1, longs)
        val cfg = rule.onNodeWithText("Fix").fetchSemanticsNode().config
        assertEquals("Options", cfg.getOrNull(SemanticsActions.OnLongClick)?.label)
    }

    @Test fun `a dimmed row ignores taps`() {
        var clicks = 0
        rule.setContent {
            KamalTheme { ThreadRow("Fix", "3h", null, false, false, true, { clicks++ }, {}) }
        }
        rule.onNodeWithText("Fix").performClick()
        assertEquals(0, clicks)
    }

    @Test fun `swiping left reveals the actions and they run`() {
        var revealed by mutableStateOf(false)
        var renamed = 0
        var deleted = 0
        rule.setContent {
            KamalTheme {
                SwipeRevealRow(revealed, { revealed = it }, { renamed++ }, { deleted++ }) {
                    ThreadRow("Fix", "3h", null, false, false, false, {}, {})
                }
            }
        }
        rule.onAllNodesWithText("Delete").assertCountEquals(0)
        rule.onNodeWithText("Fix").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertTrue(revealed)
        rule.onNodeWithText("Rename").assertIsDisplayed()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(1, deleted)
        assertEquals(0, renamed)
        assertFalse(revealed)
    }

    @Test fun `swiping right does nothing and tapping the open face closes it`() {
        var revealed by mutableStateOf(false)
        var clicks = 0
        rule.setContent {
            KamalTheme {
                SwipeRevealRow(revealed, { revealed = it }, {}, {}) {
                    ThreadRow("Fix", "3h", null, false, false, false, { clicks++ }, {})
                }
            }
        }
        rule.onNodeWithText("Fix").performTouchInput { swipeRight() }
        rule.waitForIdle()
        assertFalse(revealed)
        revealed = true
        rule.waitForIdle()
        rule.onNodeWithText("Fix").performClick()
        assertFalse(revealed)
        assertEquals(0, clicks)
    }

    @Test fun `rename and delete are also custom actions`() {
        var renamed = 0
        var deleted = 0
        rule.setContent {
            KamalTheme {
                SwipeRevealRow(false, {}, { renamed++ }, { deleted++ }) {
                    ThreadRow("Fix", "3h", null, false, false, false, {}, {})
                }
            }
        }
        val node = rule.onNodeWithText("Fix")
        val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Rename", "Delete"), actions.map { it.label })
        rule.runOnUiThread { actions.forEach { it.action() } }
        assertEquals(1, renamed)
        assertEquals(1, deleted)
    }
}
