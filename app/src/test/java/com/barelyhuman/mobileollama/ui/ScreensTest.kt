package com.barelyhuman.mobileollama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.ToolStatus
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class Recorder : AppActions {
    val calls = mutableListOf<String>()
    var saved: Pair<AppSettings, String>? = null
    override fun newThread() { calls += "newThread" }
    override fun openThread(id: String) { calls += "open:$id" }
    override fun openSettings() { calls += "openSettings" }
    override fun closeChat() { calls += "closeChat" }
    override fun respond(allow: Boolean) { calls += "respond:$allow" }
    override fun send(text: String) { calls += "send:$text" }
    override fun saveSettings(settings: AppSettings, apiKey: String) { saved = settings to apiKey }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp-xxhdpi")
class ScreensTest {
    @get:Rule val rule = createComposeRule()

    private val thread = ThreadMeta("t1", "Fix the typo", "glm-5.3", "https://ollama.com", 0, 1_700_000_000_000)

    private fun chatState(
        items: List<ChatItem> = emptyList(),
        notes: String = "",
        pending: PendingApproval? = null,
        running: Boolean = false,
    ) = UiState(
        screen = Screen.Chat, apiKey = "k", pendingApproval = pending, running = running,
        chat = ChatState("t1", "Fix the typo", "glm-5.3", items, notes),
    )

    @Test fun `the cog opens settings`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k"), rec) } }
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
        assertEquals(listOf("openSettings"), rec.calls)
    }

    @Test fun `thread list shows threads and a key banner when none is set`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(threads = listOf(thread)), rec) } }
        rule.onNodeWithText("Add your Ollama API key to get started.").assertIsDisplayed()
        rule.onNodeWithText("Fix the typo").performClick()
        rule.onNodeWithText("New thread").performClick()
        assertEquals(listOf("open:t1", "newThread"), rec.calls)
    }

    @Test fun `no banner once a key is set, and an empty list explains threads`() {
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k"), Recorder()) } }
        rule.onNodeWithText("Add your Ollama API key to get started.").assertDoesNotExist()
        rule.onNodeWithText("No threads yet", substring = true).assertIsDisplayed()
    }

    @Test fun `chat shows tool cards and the approval bar answers allow and deny`() {
        val rec = Recorder()
        val items = listOf(
            ChatItem.User(1, "make hello.txt"),
            ChatItem.ToolCall(2, "write_file", "path=hello.txt", ToolStatus.Running),
        )
        rule.setContent {
            MobileOllamaTheme { ChatScreen(chatState(items, pending = PendingApproval("write_file", "hello.txt\nhi"), running = true), rec) }
        }
        rule.onNodeWithText("make hello.txt").assertIsDisplayed()
        rule.onNodeWithText("write_file").assertIsDisplayed()
        rule.onNodeWithText("ALLOW WRITE_FILE?").assertIsDisplayed()
        rule.onNodeWithText("Allow").performClick()
        rule.onNodeWithText("Deny").performClick()
        assertEquals(listOf("respond:true", "respond:false"), rec.calls)
        rule.onNodeWithText("Stop").assertIsDisplayed()
    }

    @Test fun `typing a message sends it`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(chatState(), rec) } }
        rule.onNode(hasSetTextAction()).performTextInput("hello there")
        rule.onNodeWithText("Send").performClick()
        assertEquals(listOf("send:hello there"), rec.calls)
    }

    @Test fun `notes are visible per thread`() {
        rule.setContent { MobileOllamaTheme { ChatScreen(chatState(notes = "- Name is Priya\n"), Recorder()) } }
        rule.onNodeWithText("Notes ●").performClick()
        rule.onNodeWithText("- Name is Priya", substring = true).assertIsDisplayed()
    }

    @Test fun `empty notes say so`() {
        rule.setContent { MobileOllamaTheme { ChatScreen(chatState(), Recorder()) } }
        rule.onNodeWithText("Notes").performClick()
        rule.onNodeWithText("Nothing saved yet", substring = true).assertIsDisplayed()
    }

    @Test fun `settings save passes the edited values`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "old"), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Server URL")).performTextReplacement("https://my.server")
        rule.onNode(hasSetTextAction() and hasText("Max steps per request")).performTextReplacement("40")
        rule.onNodeWithText("Save").performClick()
        val (settings, key) = rec.saved!!
        assertEquals("https://my.server", settings.baseUrl)
        assertEquals(40, settings.maxSteps)
        assertEquals("old", key)
    }

    @Test fun `a non-numeric setting is rejected inline`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k"), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Context window (tokens)")).performTextReplacement("lots")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Context window must be a whole number.").assertIsDisplayed()
        assertTrue(rec.saved == null)
    }
}
