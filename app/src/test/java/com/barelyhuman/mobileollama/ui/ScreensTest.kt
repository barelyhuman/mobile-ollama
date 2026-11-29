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
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.data.RemoteEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class Recorder : AppActions {
    var form: SetupForm? = null
    val calls = mutableListOf<String>()
    var saved: Pair<AppSettings, String>? = null
    override fun newThread() { calls += "newThread" }
    override fun openThread(id: String) { calls += "open:$id" }
    override fun openSettings() { calls += "openSettings" }
    override fun closeChat() { calls += "closeChat" }
    override fun respond(allow: Boolean) { calls += "respond:$allow" }
    override fun send(text: String) { calls += "send:$text" }
    override fun chooseWorkspace(workspace: String) { calls += "workspace:$workspace" }
    override fun answerHostKey(trust: Boolean) { calls += "hostkey:$trust" }
    override fun openRemoteSetup() { calls += "openRemoteSetup" }
    override fun testEnvironment(id: String) { calls += "test:$id" }
    override fun removeEnvironment(id: String) { calls += "remove:$id" }
    override fun startRemoteSetup(form: SetupForm) { this.form = form }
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

    private val machine = RemoteEnvironment("e1", "Build box", "https://203.0.113.7:8443", "ab".repeat(32))

    @Test fun `choosing where a thread works lists the phone and each machine`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", environments = listOf(machine), workspacePickerOpen = true), rec) } }
        rule.onNodeWithText("This phone").assertIsDisplayed()
        rule.onNodeWithText("Files only. No shell.").assertIsDisplayed()
        rule.onNodeWithText("Files and a shell on your machine.").assertIsDisplayed()
        rule.onNodeWithText("Build box").performClick()
        assertEquals(listOf("workspace:remote:e1"), rec.calls)
    }

    @Test fun `threads on a machine say so in the list`() {
        val onMachine = thread.copy(workspace = "remote:e1")
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(onMachine), environments = listOf(machine)), Recorder()) } }
        rule.onNodeWithText("glm-5.3 · Build box", substring = true).assertIsDisplayed()
    }

    @Test fun `settings lists machines and can test, remove and add one`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(machine), environmentMessage = "Build box: connected, 6 tools available"), rec) } }
        rule.onNodeWithText("Build box").assertIsDisplayed()
        rule.onNodeWithText("Build box: connected, 6 tools available").assertIsDisplayed()
        rule.onNodeWithText("Test").performClick()
        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("Set up a machine").performClick()
        assertEquals(listOf("test:e1", "remove:e1", "openRemoteSetup"), rec.calls)
    }

    @Test fun `setup validates the form before connecting`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup), rec) } }
        rule.onNodeWithText("Connect and set up").performClick()
        rule.onNodeWithText("Enter the machine's host name or IP address.").assertIsDisplayed()
        assertTrue(rec.form == null)
    }

    @Test fun `setup passes what was typed and never shows the secret`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Host or IP address")).performTextReplacement("203.0.113.7")
        rule.onNode(hasSetTextAction() and hasText("SSH password")).performTextReplacement("s3cret-pass")
        rule.onNodeWithText("s3cret-pass").assertDoesNotExist() // masked
        rule.onNodeWithText("Connect and set up").performClick()
        val form = rec.form!!
        assertEquals("203.0.113.7", form.host)
        assertEquals(22, form.sshPort)
        assertEquals("root", form.user)
        assertEquals(8443, form.httpsPort)
        assertEquals("s3cret-pass", (form.auth as SshAuth.Password).password)
    }

    @Test fun `the host key dialog shows the fingerprint and answers`() {
        val rec = Recorder()
        val state = UiState(screen = Screen.RemoteSetup, setup = SetupState(running = true, log = listOf("Connecting to h"), hostKeyPrompt = HostKeyPrompt("203.0.113.7", "ssh-ed25519", "SHA256:AbCdEf")))
        rule.setContent { MobileOllamaTheme { RemoteSetupScreen(state, rec) } }
        rule.onNodeWithText("Is this the right server?").assertIsDisplayed()
        rule.onNodeWithText("SHA256:AbCdEf").assertIsDisplayed()
        rule.onNodeWithText("Trust and continue").performClick()
        assertEquals(listOf("hostkey:true"), rec.calls)
    }

    @Test fun `setup shows progress, then the result or a firewall warning`() {
        rule.setContent { MobileOllamaTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup, setup = SetupState(running = true, log = listOf("Installing Java"))), Recorder()) } }
        rule.onNodeWithText("Installing Java").assertIsDisplayed()
        rule.onNodeWithText("Connect and set up").assertDoesNotExist()
    }

    @Test fun `a finished setup with a warning explains the next step`() {
        val state = UiState(screen = Screen.RemoteSetup, setup = SetupState(finished = true, warning = "This phone cannot reach it yet. Allow TCP port 8443."))
        rule.setContent { MobileOllamaTheme { RemoteSetupScreen(state, Recorder()) } }
        rule.onNodeWithText("Allow TCP port 8443.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
    }
}

