package com.barelyhuman.kamal.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.barelyhuman.kamal.assistant.ChatItem
import com.barelyhuman.kamal.models.LocalModel
import com.barelyhuman.kamal.models.Recommended
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h900dp-xxhdpi")
class ReasoningUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun `a finished thought is a collapsed chip that opens and closes`() {
        val item = ChatItem.Assistant(1, "answer", "step one\nstep two", thinking = false, thoughtMs = 12_000)
        rule.setContent { KamalTheme { ThoughtChip(item) } }
        rule.onNodeWithText("Thought for 12s").assertIsDisplayed()
        rule.onNodeWithText("step one", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Thought for 12s").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("step one", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Thought for 12s").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("step one", substring = true).assertDoesNotExist()
    }

    @Test fun `a thought with no time is just Thought`() {
        rule.setContent { KamalTheme { ThoughtChip(ChatItem.Assistant(1, "", "hm")) } }
        rule.onNodeWithText("Thought").assertIsDisplayed()
        assertEquals("Thought for 1m 5s", thoughtLabel(65_000))
    }

    @Test fun `a live thought shows the last six lines under Thinking`() {
        val reasoning = (1..9).joinToString("\n") { "idea $it" }
        rule.setContent { KamalTheme { ThoughtChip(ChatItem.Assistant(1, "", reasoning, thinking = true)) } }
        rule.onNodeWithText("Thinking…").assertIsDisplayed()
        rule.onNodeWithText("idea 9", substring = true).assertIsDisplayed()
        rule.onNodeWithText("idea 4", substring = true).assertIsDisplayed() // 4..9 is the last six
        rule.onNodeWithText("idea 3", substring = true).assertDoesNotExist()
    }

    @Test fun `the Think pill toggles and is hidden when nothing listens`() {
        var think = false
        rule.setContent {
            KamalTheme { Composer("hi", {}, {}, {}, false, false, "qwen3", {}, think = think, onThinkChange = { think = it }) }
        }
        rule.onNodeWithText("Think").assertIsDisplayed().performClick()
        assertTrue(think)
    }

    @Test fun `no Think pill without a listener`() {
        rule.setContent { KamalTheme { Composer("hi", {}, {}, {}, false, false, "qwen3", {}) } }
        rule.onNodeWithText("Think").assertDoesNotExist()
    }

    private fun chatHost(truncated: Boolean, running: Boolean, actions: AppActions) {
        val chat = ChatState("t", "Title", "m.gguf", listOf(ChatItem.User(1, "q"), ChatItem.Assistant(2, "partial answer")), "", truncated = truncated)
        rule.setContent { KamalTheme { ChatScreen(UiState(screen = Screen.Chat, chat = chat, running = running), actions) } }
    }

    @Test fun `Continue under a cut-off reply asks to continue`() {
        var continued = 0
        chatHost(truncated = true, running = false, actions = object : AppActions { override fun continueReply() { continued++ } })
        rule.onNodeWithText("Cut off at the reply limit", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Continue").performClick()
        assertEquals(1, continued)
    }

    @Test fun `no Continue unless the reply was cut off and nothing is running`() {
        chatHost(truncated = false, running = false, actions = object : AppActions {})
        rule.onNodeWithText("Continue").assertDoesNotExist()
    }

    @Test fun `the Models screen suggests models for this phone and downloads one`() {
        var picked: Recommended? = null
        val state = UiState(screen = Screen.Models, totalRamBytes = 6_000_000_000)
        rule.setContent { KamalTheme { ModelsScreen(state, object : AppActions { override fun downloadRecommended(pick: Recommended) { picked = pick } }) } }
        rule.onNodeWithText("Recommended for this phone").assertIsDisplayed()
        rule.onNodeWithText("Qwen3 1.7B").assertIsDisplayed()
        rule.onNodeWithText("about 9 tok/s", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("Download")[0].performClick()
        assertEquals("Qwen3 1.7B", picked?.label)
    }

    @Test fun `a repository's files say what their labels mean, and the key opens`() {
        val state = UiState(
            screen = Screen.Models, totalRamBytes = 8_000_000_000,
            models = ModelsState(repo = "unsloth/Qwen3-4B-GGUF", files = listOf(
                com.barelyhuman.kamal.models.HfFile("Qwen3-4B-Q4_K_M.gguf", 2_500_000_000, null),
                com.barelyhuman.kamal.models.HfFile("Qwen3-4B-IQ3_XXS.gguf", 1_600_000_000, null),
            )),
        )
        rule.setContent { KamalTheme { ModelsScreen(state, object : AppActions {}) } }
        rule.onNodeWithText("4-bit, medium · the usual pick: close to full quality").assertIsDisplayed()
        rule.onNodeWithText("3-bit, i-quant, extra-extra small", substring = true).assertIsDisplayed()
        rule.onNodeWithText("What do Q4_K_M, IQ4_XS… mean?").performClick()
        rule.onNodeWithText("Reading a model's file name").assertIsDisplayed()
        rule.onNodeWithText("Got it").performClick()
        rule.onNodeWithText("Reading a model's file name").assertDoesNotExist()
    }

    @Test fun `a suggested model already on the phone says Downloaded`() {
        val state = UiState(
            screen = Screen.Models, totalRamBytes = 6_000_000_000,
            installed = listOf(LocalModel("ibm-granite__granite-4.0-h-micro-GGUF__granite-4.0-h-micro-Q4_K_M.gguf", 1_942_564_512)),
        )
        rule.setContent { KamalTheme { ModelsScreen(state, object : AppActions {}) } }
        rule.onNodeWithText("Downloaded").assertIsDisplayed()
    }

    @Test fun `with no model the thread list offers the top pick and more models`() {
        var picked: Recommended? = null
        var more = 0
        val state = UiState(totalRamBytes = 8_000_000_000)
        rule.setContent {
            KamalTheme {
                ThreadListScreen(state, object : AppActions {
                    override fun downloadRecommended(pick: Recommended) { picked = pick }
                    override fun openModels() { more++ }
                })
            }
        }
        rule.onNodeWithText("Start with Qwen3 1.7B · 1.1 GB").assertIsDisplayed()
        rule.onNodeWithText("about 9 tok/s").assertIsDisplayed()
        rule.onNodeWithText("Download").performClick()
        assertEquals("Qwen3 1.7B", picked?.label)
        rule.onNodeWithText("More models").performClick()
        assertEquals(1, more)
    }

    @Test fun `no start banner once a chat model is installed`() {
        val state = UiState(totalRamBytes = 8_000_000_000, installed = listOf(LocalModel("a__b__model-Q4_K_M.gguf", 1_000)))
        rule.setContent { KamalTheme { ThreadListScreen(state, object : AppActions {}) } }
        rule.onNodeWithText("More models").assertDoesNotExist()
    }
}
