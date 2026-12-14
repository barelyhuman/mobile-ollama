package com.barelyhuman.kamal.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.barelyhuman.kamal.models.LocalModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h900dp-xxhdpi")
class ComposerTest {
    @get:Rule val rule = createComposeRule()

    private fun host(initial: String = "", running: Boolean = false, locked: Boolean = false, onSend: () -> Unit = {}) {
        rule.setContent {
            KamalTheme {
                var text by remember { mutableStateOf(initial) }
                Composer(text, { text = it }, onSend, {}, running, locked, "qwen3", {})
            }
        }
    }

    private val chip = "Choose model, now qwen3"

    @Test fun `chip appears only when focused or non-empty`() {
        host()
        rule.onNodeWithContentDescription(chip).assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription(chip).assertIsDisplayed()
    }

    @Test fun `non-empty text shows the chip and send works`() {
        var sent = 0
        host(initial = "hi", onSend = { sent++ })
        rule.onNodeWithContentDescription(chip).assertIsDisplayed()
        rule.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
        assertEquals(1, sent)
    }

    @Test fun `send is disabled when blank`() {
        host()
        rule.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test fun `locked disables send even with text`() {
        host(initial = "hi", locked = true)
        rule.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test fun `running shows Stop instead of Send`() {
        host(initial = "hi", running = true)
        rule.onNodeWithText("Stop").assertIsDisplayed()
        rule.onNodeWithContentDescription("Send").assertDoesNotExist()
    }

    @Test fun `sheet lists models, marks current, and picking calls onPick`() {
        var picked: String? = null
        var more = false
        rule.setContent {
            KamalTheme {
                ModelSheet(
                    true, listOf(LocalModel("a__b__model-Q4_K_M.gguf", 2_500_000_000), LocalModel("c.gguf", 0)), "a__b__model-Q4_K_M.gguf",
                    onPick = { picked = it }, onGetMore = { more = true }, onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("Model").assertIsDisplayed()
        rule.onNodeWithText("model-Q4_K_M").assertIsDisplayed()
        rule.onNodeWithText("2.5 GB · current").assertIsDisplayed()
        rule.onNodeWithContentDescription("Current model").assertIsDisplayed()
        rule.onNodeWithText("c").performClick()
        assertEquals("c.gguf", picked)
        rule.onNodeWithText("Get more models").performClick()
        assertTrue(more)
    }

    @Test fun `sheet leaves out files that cannot chat`() {
        rule.setContent {
            KamalTheme {
                ModelSheet(
                    true, listOf(LocalModel("o__r__chat-Q4_K_M.gguf", 1), LocalModel("o__r__mtp-chat-Q6_K.gguf", 1), LocalModel("o__r__mmproj-F16.gguf", 1)),
                    null, onPick = {}, onGetMore = {}, onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("chat-Q4_K_M").assertIsDisplayed()
        rule.onNodeWithText("mtp-chat-Q6_K").assertDoesNotExist()
        rule.onNodeWithText("mmproj-F16").assertDoesNotExist()
    }

    @Test fun `sheet is absent when not visible`() {
        rule.setContent { KamalTheme { ModelSheet(false, emptyList(), null, {}, {}, {}) } }
        rule.onNodeWithText("Model").assertDoesNotExist()
    }
}
