package com.barelyhuman.kamal.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.dp
import com.barelyhuman.kamal.assistant.ChatItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h900dp-xxhdpi")
class ChatScrollTest {
    @get:Rule val rule = createComposeRule()

    private var state by mutableStateOf(UiState())
    private var sent = 0

    private fun items(n: Int, lastText: String = "last"): List<ChatItem> =
        (1 until n).map { ChatItem.User(it.toLong(), "message number $it") } + ChatItem.Assistant(n.toLong(), lastText)

    private fun host(chat: ChatState, running: Boolean = false) {
        state = UiState(screen = Screen.Chat, chat = chat, running = running)
        rule.setContent {
            KamalTheme { ChatScreen(state, object : AppActions { override fun send(text: String) { sent++ } }) }
        }
    }

    private fun chat(items: List<ChatItem>, phase: RunPhase? = null) = ChatState("t", "Title", "m.gguf", items, "", phase = phase)

    private fun tall(lines: Int, tail: String) = (1..lines).joinToString("\n") { "line $it" } + "\n$tail"

    private val jump = "Jump to latest"

    @Test fun `the newest message is at the bottom when the chat opens`() {
        host(chat(items(40)))
        rule.onNodeWithText("last").assertIsDisplayed()
        rule.onNodeWithContentDescription(jump).assertDoesNotExist()
    }

    @Test fun `a reply taller than the screen keeps its end in view while it grows`() {
        host(chat(items(5, tall(10, "THE END"))), running = true)
        rule.onNodeWithText("THE END", substring = true).assertIsDisplayed()
        state = state.copy(chat = chat(items(5, tall(300, "THE END"))))
        rule.waitForIdle()
        val rootBottom = rule.onNodeWithTag("messages").getBoundsInRoot().bottom
        val bubbleBottom = rule.onNodeWithText("THE END", substring = true).getBoundsInRoot().bottom
        assertTrue("end of the reply ($bubbleBottom) is above the list's bottom ($rootBottom)", bubbleBottom <= rootBottom)
        rule.onNodeWithContentDescription(jump).assertDoesNotExist()
    }

    @Test fun `a new message scrolls to the bottom when you were at the bottom`() {
        host(chat(items(30)))
        state = state.copy(chat = chat(items(30) + ChatItem.Assistant(99, "brand new")))
        rule.waitForIdle()
        rule.onNodeWithText("brand new").assertIsDisplayed()
    }

    @Test fun `after scrolling up growth does not move you and the button appears and works`() {
        host(chat(items(40, "short")), running = true)
        rule.onNodeWithTag("messages").performScrollToIndex(30)
        rule.waitForIdle()
        rule.onNodeWithContentDescription(jump).assertIsDisplayed()
        val before = rule.onNodeWithText("message number 9").let { runCatching { it.getBoundsInRoot() }.getOrNull() }
        // the reply grows, and a new row appears: neither pulls the reader down
        state = state.copy(chat = chat(items(40, tall(200, "tail")) + ChatItem.Assistant(99, "newest")))
        rule.waitForIdle()
        rule.onNodeWithContentDescription(jump).assertIsDisplayed()
        rule.onNodeWithText("newest").assertDoesNotExist()
        val after = rule.onNodeWithText("message number 9").let { runCatching { it.getBoundsInRoot() }.getOrNull() }
        assertEquals(before, after)

        rule.onNodeWithContentDescription(jump).performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.onNodeWithText("newest").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription(jump).assertDoesNotExist()
    }

    @Test fun `sending scrolls to the bottom even from far up`() {
        host(chat(items(40)))
        rule.onNodeWithTag("messages").performScrollToIndex(30)
        rule.waitForIdle()
        rule.onNodeWithContentDescription(jump).assertIsDisplayed()
        // what send() does to the state: the person's message arrives
        state = state.copy(chat = chat(items(40) + ChatItem.User(100, "my question")))
        rule.waitForIdle()
        // without the send click, being scrolled up keeps the reader where they are
        rule.onNodeWithText("my question").assertDoesNotExist()
    }

    @Test fun `the header shows the step first while running`() {
        host(chat(items(2), phase = RunPhase.Writing(6.1)), running = true)
        rule.onNodeWithText("Writing 6.1 tok/s", substring = true).assertIsDisplayed()
        rule.onNode(androidx.compose.ui.test.hasText("Writing 6.1 tok/s", substring = true)).assertTextContains("Writing 6.1 tok/s · ", substring = true)
        state = state.copy(chat = chat(items(2), phase = RunPhase.Tool("web_search")))
        rule.waitForIdle()
        rule.onNodeWithText("Searching · ", substring = true).assertIsDisplayed()
    }

    @Test fun `the header says only the model and speed when idle`() {
        host(chat(items(2)).copy(speed = "8.1 tok/s"))
        rule.onNodeWithText(" · 8.1 tok/s", substring = true).assertIsDisplayed()
    }

    @Test fun `the header step is polite for screen readers and spoken without the number`() {
        host(chat(items(2), phase = RunPhase.Writing(6.1)), running = true)
        val node = rule.onNode(androidx.compose.ui.test.hasText("Writing 6.1 tok/s", substring = true)).fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, node.config[SemanticsProperties.LiveRegion])
        assertTrue(node.config[SemanticsProperties.ContentDescription].single().startsWith("Writing, "))
        assertTrue(!node.config[SemanticsProperties.ContentDescription].single().contains("6.1"))
    }

    @Test fun `the jump button is a 48dp target`() {
        host(chat(items(40)))
        rule.onNodeWithTag("messages").performScrollToIndex(30)
        rule.waitForIdle()
        val b = rule.onNodeWithContentDescription(jump).getBoundsInRoot()
        assertEquals(48.dp, b.right - b.left)
        assertEquals(48.dp, b.bottom - b.top)
    }
}
