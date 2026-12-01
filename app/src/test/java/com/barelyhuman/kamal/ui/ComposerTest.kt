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
import com.barelyhuman.kamal.agent.ModelInfo
import org.junit.Assert.assertEquals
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
        rule.setContent {
            KamalTheme {
                ModelSheet(true, listOf(ModelInfo("a", 65_000_000_000), ModelInfo("b", null)), false, "a", null, { picked = it }, {})
            }
        }
        rule.onNodeWithText("Model").assertIsDisplayed()
        rule.onNodeWithText("65 GB · current").assertIsDisplayed()
        rule.onNodeWithContentDescription("Current model").assertIsDisplayed()
        rule.onNodeWithText("b").performClick()
        assertEquals("b", picked)
    }

    @Test fun `sheet is absent when not visible`() {
        rule.setContent { KamalTheme { ModelSheet(false, emptyList(), false, null, null, {}, {}) } }
        rule.onNodeWithText("Model").assertDoesNotExist()
    }
}
