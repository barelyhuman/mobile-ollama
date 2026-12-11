package com.barelyhuman.kamal.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onAllNodesWithTag
import com.barelyhuman.kamal.agent.ModelInfo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.barelyhuman.kamal.agent.AppSettings
import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.ToolStatus
import com.barelyhuman.kamal.agent.thread.ThreadMeta
import com.barelyhuman.kamal.bootstrap.SshAuth
import com.barelyhuman.kamal.bootstrap.boxd.BoxdRegion
import com.barelyhuman.kamal.bootstrap.digitalocean.DoRegion
import com.barelyhuman.kamal.bootstrap.digitalocean.DoSize
import com.barelyhuman.kamal.data.BoxdOrphan
import com.barelyhuman.kamal.data.RemoteEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class Recorder : AppActions {
    var created: Triple<String, String, String>? = null
    var form: SetupForm? = null
    val calls = mutableListOf<String>()
    var saved: Pair<AppSettings, String>? = null
    var alwaysAllow: Boolean? = null
    override fun setAlwaysAllow(on: Boolean) { alwaysAllow = on }
    override fun newThread() { calls += "newThread" }
    override fun openThread(id: String) { calls += "open:$id" }
    override fun openSettings() { calls += "openSettings" }
    override fun closeChat() { calls += "closeChat" }
    override fun respond(allow: Boolean) { calls += "respond:$allow" }
    override fun deleteThread(id: String) { calls += "delete:$id" }
    override fun chooseThreadModel(model: String) { calls += "model:$model" }
    override fun send(text: String) { calls += "send:$text" }
    override fun chooseWorkspace(workspace: String) { calls += "workspace:$workspace" }
    override fun answerHostKey(trust: Boolean) { calls += "hostkey:$trust" }
    override fun openRemoteSetup() { calls += "openRemoteSetup" }
    override fun testEnvironment(id: String) { calls += "test:$id" }
    override fun removeEnvironment(id: String) { calls += "remove:$id" }
    override fun renameThread(id: String, title: String) { calls += "rename:$id:$title" }
    override fun openDigitalOcean() { calls += "openDigitalOcean" }
    override fun connectDigitalOcean(token: String) { calls += "connectDo:$token" }
    override fun deleteMachine(id: String) { calls += "deleteMachine:$id" }
    override fun deleteOrphan(id: Long) { calls += "deleteOrphan:$id" }
    override fun dismissDigitalOceanFailure() { calls += "dismissDoFailure" }
    override fun dismissCrash() { calls += "dismissCrash" }
    override fun shareLog() { calls += "shareLog" }
    override fun copyLog() { calls += "copyLog" }
    override fun clearLog() { calls += "clearLog" }
    override fun cancelDigitalOceanSetup() { calls += "cancelDo" }
    override fun createDigitalOceanMachine(name: String, region: String, size: String) { created = Triple(name, region, size) }
    override fun openBoxd() { calls += "openBoxd" }
    override fun connectBoxd(key: String) { calls += "connectBoxd:$key" }
    override fun createBoxdMachine(name: String, region: String, vcpu: Int) { calls += "createBoxd:$name:$region:$vcpu" }
    override fun cancelBoxdSetup() { calls += "cancelBoxd" }
    override fun dismissBoxdFailure() { calls += "dismissBoxdFailure" }
    override fun deleteBoxdOrphan(id: String) { calls += "deleteBoxdOrphan:$id" }
    override fun forgetBoxdKey() { calls += "forgetBoxdKey" }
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
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k"), rec) } }
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
        assertEquals(listOf("openSettings"), rec.calls)
    }

    @Test fun `thread list shows threads and a key banner when none is set`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(threads = listOf(thread)), rec) } }
        rule.onNodeWithText("Add your Ollama API key to get started.").assertIsDisplayed()
        rule.onNodeWithText("Fix the typo").performClick()
        rule.onNodeWithContentDescription("New thread").performClick()
        assertEquals(listOf("open:t1", "newThread"), rec.calls)
    }

    @Test fun `no banner once a key is set, and an empty list explains threads`() {
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k"), Recorder()) } }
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
            KamalTheme { ChatScreen(chatState(items, pending = PendingApproval("write_file", "hello.txt\nhi"), running = true), rec) }
        }
        rule.onNodeWithText("make hello.txt").assertIsDisplayed()
        // a group with a call still running is open: headed "Working…", with the call's own row under it
        rule.onNodeWithText("Working…").assertIsDisplayed()
        rule.onNodeWithText("Writing hello.txt").assertIsDisplayed()
        rule.onNodeWithText("Allow write_file?").assertIsDisplayed()
        rule.onNodeWithText("Allow").performClick()
        rule.onNodeWithText("Deny").performClick()
        assertEquals(listOf("respond:true", "respond:false"), rec.calls)
        rule.onNodeWithText("Stop").assertIsDisplayed()
    }

    @Test fun `runs of tool calls fold into one line that opens on tap and flags failures`() {
        val items = listOf(
            ChatItem.User(1, "go"),
            ChatItem.ToolCall(2, "read_file", "path=a", ToolStatus.Done, "x"),
            ChatItem.ToolCall(3, "run_command", "command=ls", ToolStatus.Error, "error: nope"),
            ChatItem.ToolCall(4, "grep", "pattern=p", ToolStatus.Done, "y"),
            ChatItem.Assistant(5, "finished"),
        )
        rule.setContent { KamalTheme { ChatScreen(chatState(items), Recorder()) } }
        val summary = "Read 1 file · ran 1 command · searched 1 time · 1 failed"
        rule.onNodeWithText(summary).assertIsDisplayed()
        rule.onNodeWithText("Ran ls").assertDoesNotExist() // folded
        rule.onNodeWithText(summary).performClick()
        rule.onNodeWithText(summary).assertIsDisplayed() // now the open card's header
        rule.onNodeWithText("Ran ls").assertIsDisplayed()
        rule.onNodeWithText("failed").assertIsDisplayed()
        rule.onNodeWithText("error: nope").assertDoesNotExist() // output opens on its own tap
        rule.onNodeWithText("Ran ls").performClick()
        rule.onNodeWithText("error: nope").assertIsDisplayed()
        rule.onNodeWithText("finished").assertIsDisplayed()
    }

    @Test fun `typing a message sends it`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ChatScreen(chatState(), rec) } }
        rule.onNode(hasSetTextAction()).performTextInput("hello there")
        rule.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("send:hello there"), rec.calls)
    }

    @Test fun `notes are visible per thread`() {
        rule.setContent { KamalTheme { ChatScreen(chatState(notes = "- Name is Priya\n"), Recorder()) } }
        rule.onNodeWithContentDescription("Thread options").performClick()
        rule.onNodeWithText("Saved").assertIsDisplayed() // the menu says notes exist
        rule.onNodeWithText("Notes").performClick()
        rule.onNodeWithText("- Name is Priya", substring = true).assertIsDisplayed()
    }

    @Test fun `empty notes say so`() {
        rule.setContent { KamalTheme { ChatScreen(chatState(), Recorder()) } }
        rule.onNodeWithContentDescription("Thread options").performClick()
        rule.onNodeWithText("Saved").assertDoesNotExist()
        rule.onNodeWithText("Notes").performClick()
        rule.onNodeWithText("Nothing saved yet", substring = true).assertIsDisplayed()
    }

    @Test fun `settings save passes the edited values`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "old"), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Server URL")).performTextReplacement("https://my.server")
        rule.onNodeWithText("Always allow").performClick()
        assertEquals(true, rec.alwaysAllow) // applied on tap, before Save
        rule.onNodeWithText("Save").performClick()
        val (settings, key) = rec.saved!!
        assertEquals("https://my.server", settings.baseUrl)
        assertTrue(settings.alwaysAllow)
        assertEquals("old", key)
    }

    @Test fun `a non-numeric setting is rejected inline`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k"), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Context window (tokens)")).performTextReplacement("lots")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Context window must be a whole number.").assertIsDisplayed()
        assertTrue(rec.saved == null)
    }

    private val machine = RemoteEnvironment("e1", "Build box", "https://203.0.113.7:8443", "ab".repeat(32))

    @Test fun `choosing where a thread works lists the phone and each machine`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", environments = listOf(machine), workspacePickerOpen = true), rec) } }
        rule.onNodeWithText("This phone").assertIsDisplayed()
        rule.onNodeWithText("Files only. No shell.").assertIsDisplayed()
        rule.onNodeWithText("Files and a shell on your machine.").assertIsDisplayed()
        rule.onNodeWithText("Build box").performClick()
        assertEquals(listOf("workspace:remote:e1"), rec.calls)
    }

    @Test fun `each thread in the list says in words what it needs from you`() {
        val threads = listOf("a", "b", "c", "d", "e", "f").map { thread.copy(id = it, title = "Thread $it") }
        val status = mapOf(
            "a" to ThreadStatus.NeedsApproval, "b" to ThreadStatus.Running, "c" to ThreadStatus.NewReply,
            "d" to ThreadStatus.Failed, "e" to ThreadStatus.Stopped,
        ) // "f" has nothing to flag
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = threads, threadStatus = status), Recorder()) } }
        rule.onNodeWithText("Approve").assertIsDisplayed()
        rule.onNodeWithText("Running").assertIsDisplayed()
        rule.onNodeWithText("New reply").assertIsDisplayed()
        rule.onNodeWithText("Failed").assertIsDisplayed()
        rule.onNodeWithText("Stopped").assertIsDisplayed()
        rule.onNodeWithContentDescription("Status: Needs your approval").assertIsDisplayed()
        // a red dot only where the person is needed: the approval and the new reply
        rule.onAllNodesWithTag("attention-dot", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test fun `threads on a machine say so in the list`() {
        val onMachine = thread.copy(workspace = "remote:e1")
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(onMachine), environments = listOf(machine)), Recorder()) } }
        // the row no longer shows where it lives in text; a screen reader still hears it
        rule.onNodeWithContentDescription("On Build box", substring = true).assertExists()
    }

    @Test fun `the chat header says which model and machine the thread uses`() {
        val base = chatState()
        rule.setContent { KamalTheme { ChatScreen(base.copy(chat = base.chat!!.copy(workspace = "remote:e1", workspaceLabel = "Build box")), Recorder()) } }
        rule.onNodeWithText("glm-5.3 · Build box", substring = true).assertIsDisplayed()
    }

    @Test fun `settings lists machines and can test, remove and add one`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(machine), environmentMessage = "Build box: connected, 6 tools available"), rec) } }
        rule.onNodeWithText("Build box").assertIsDisplayed()
        rule.onNodeWithText("Build box: connected, 6 tools available").assertIsDisplayed()
        rule.onNodeWithText("Test").performClick()
        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("Use my own server (SSH)").performClick()
        assertEquals(listOf("test:e1", "remove:e1", "openRemoteSetup"), rec.calls)
    }

    @Test fun `setup validates the form before connecting`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup), rec) } }
        rule.onNodeWithText("Connect and set up").performClick()
        rule.onNodeWithText("Enter the machine's host name or IP address.").assertIsDisplayed()
        assertTrue(rec.form == null)
    }

    @Test fun `setup passes what was typed and never shows the secret`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup), rec) } }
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
        rule.setContent { KamalTheme { RemoteSetupScreen(state, rec) } }
        rule.onNodeWithText("Is this the right server?").assertIsDisplayed()
        rule.onNodeWithText("SHA256:AbCdEf").assertIsDisplayed()
        rule.onNodeWithText("Trust and continue").performClick()
        assertEquals(listOf("hostkey:true"), rec.calls)
    }

    @Test fun `setup shows progress, then the result or a firewall warning`() {
        rule.setContent { KamalTheme { RemoteSetupScreen(UiState(screen = Screen.RemoteSetup, setup = SetupState(running = true, log = listOf("Installing Java"))), Recorder()) } }
        rule.onNodeWithText("Installing Java").assertIsDisplayed()
        rule.onNodeWithText("Connect and set up").assertDoesNotExist()
    }

    @Test fun `a finished setup with a warning explains the next step`() {
        val state = UiState(screen = Screen.RemoteSetup, setup = SetupState(finished = true, warning = "This phone cannot reach it yet. Allow TCP port 8443."))
        rule.setContent { KamalTheme { RemoteSetupScreen(state, Recorder()) } }
        rule.onNodeWithText("Allow TCP port 8443.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
    }

    private val doMachine = machine.copy(id = "do1", name = "Cloud box", provider = "digitalocean", providerId = "77", monthlyUsd = 12.0)

    private fun connected(creating: Boolean = false, finished: Boolean = false, log: List<String> = emptyList(), warning: String? = null) = UiState(
        screen = Screen.DigitalOceanSetup,
        digitalOcean = DigitalOceanState(
            connected = true, hasSavedToken = true, creating = creating, finished = finished, log = log, warning = warning,
            regions = listOf(DoRegion("nyc3", "New York 3", true), DoRegion("sfo3", "San Francisco 3", true)),
            sizes = listOf(
                DoSize("s-1vcpu-2gb", 2048, 1, 50, 12.0, 0.018, listOf("nyc3", "sfo3"), true),
                DoSize("s-2vcpu-4gb", 4096, 2, 80, 24.0, 0.036, listOf("nyc3"), true),
                DoSize("s-1vcpu-1gb", 1024, 1, 25, 6.0, 0.009, listOf("nyc3"), true),
            ),
        ),
    )

    @Test fun `settings offers both ways to add a machine and shows what a cloud machine costs`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Create a DigitalOcean machine").performClick()
        rule.onNodeWithText("Use my own server (SSH)").assertIsDisplayed()
        rule.onNodeWithText("https://203.0.113.7:8443  ·  about \$12/month at DigitalOcean").assertIsDisplayed()
        assertEquals(listOf("openDigitalOcean"), rec.calls)
    }

    @Test fun `a cloud machine is deleted only after an explicit confirmation that mentions the charges stopping`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        assertTrue("nothing yet", rec.calls.isEmpty())
        rule.onNodeWithText("its charges stop", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Only remove from this app").assertIsDisplayed()
        rule.onNodeWithText("Delete machine").performClick()
        assertEquals(listOf("deleteMachine:do1"), rec.calls)
    }

    @Test fun `a leftover machine that may still be billing can be deleted from settings`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", orphanDroplets = listOf(624880369L)), rec) } }
        rule.onNodeWithText("Leftover machine (droplet 624880369)").assertIsDisplayed()
        rule.onNodeWithText("may still be billing", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Delete now").performClick()
        assertEquals(listOf("deleteOrphan:624880369"), rec.calls)
    }

    @Test fun `without a token the screen asks for one with the permissions it needs`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(UiState(screen = Screen.DigitalOceanSetup), rec) } }
        rule.onNodeWithText("droplet create, read and delete", substring = true).assertIsDisplayed()
        rule.onNodeWithText("snapshots and VPCs", substring = true).assertIsDisplayed()
        rule.onNode(hasSetTextAction() and hasText("DigitalOcean API token")).performTextReplacement("dop_v1_abc")
        rule.onNodeWithText("dop_v1_abc").assertDoesNotExist() // masked
        rule.onNodeWithText("Connect").performClick()
        assertEquals(listOf("connectDo:dop_v1_abc"), rec.calls)
    }

    @Test fun `choosing a size shows its price and creating needs a confirmation that states the cost`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(connected(), rec) } }
        // the cheapest suitable size starts selected (its row carries a check mark), and every option shows its price
        rule.onNodeWithText("1 vCPU, 2 GB RAM, 50 GB disk", substring = true).assertExists()
        rule.onNodeWithText("\$12.00/month (\$0.018/hour)").assertExists()
        rule.onNodeWithText("\$24.00/month (\$0.036/hour)").assertExists()
        rule.onNodeWithText("2 vCPU, 4 GB RAM, 80 GB disk", substring = true).performClick()
        rule.onNodeWithText("Create machine (\$24/month)").performClick()
        assertTrue("nothing is created before confirming", rec.created == null)
        rule.onNodeWithText("DigitalOcean will charge your account", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Create").performClick()
        assertEquals(Triple("kamal", "nyc3", "s-2vcpu-4gb"), rec.created)
    }

    @Test fun `sizes too small for builds are not offered`() {
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(connected(), Recorder()) } }
        rule.onNodeWithText("1 vCPU, 1 GB RAM, 25 GB disk", substring = true).assertDoesNotExist()
    }

    @Test fun `while creating there is progress and a way to cancel that deletes the machine`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(connected(creating = true, log = listOf("Creating the machine at DigitalOcean")), rec) } }
        rule.onNodeWithText("Creating the machine at DigitalOcean").assertIsDisplayed()
        rule.onNodeWithText("Cancel and delete the machine").performClick()
        assertEquals(listOf("cancelDo"), rec.calls)
    }

    @Test fun `when it is done the person is told what to do next`() {
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(connected(finished = true), Recorder()) } }
        rule.onNodeWithText("Done. The machine is ready", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
    }

    // ---- failures must be visible on a real phone screen ----

    private val manyRegions = (1..25).map { DoRegion("r$it", "Region number $it", true) }

    private fun busyForm(error: String? = null, failed: Boolean = false, log: List<String> = emptyList()) = UiState(
        screen = Screen.DigitalOceanSetup,
        digitalOcean = DigitalOceanState(
            connected = true, hasSavedToken = true, error = error, failed = failed, log = log, regions = manyRegions,
            sizes = listOf(DoSize("s-1vcpu-2gb", 2048, 1, 50, 12.0, 0.018, manyRegions.map { it.slug }, true)),
        ),
    )

    @Test @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h700dp-xxhdpi")
    fun `an error on the options form is at the top, not below a long list of regions`() {
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(busyForm(error = "The saved DigitalOcean token could not be read."), Recorder()) } }
        rule.onNodeWithText("The saved DigitalOcean token could not be read.").assertIsDisplayed()
    }

    @Test @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h700dp-xxhdpi")
    fun `after a failed creation the error and the log stay on screen with a way back`() {
        val rec = Recorder()
        val state = busyForm(error = "Could not log in to the new machine within 8 minutes (Connection refused).", failed = true,
            log = listOf("Generating one-time keys", "Machine created (droplet 77); waiting for it to start"))
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(state, rec) } }
        rule.onNodeWithText("Could not log in to the new machine", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Machine created (droplet 77); waiting for it to start").assertIsDisplayed()
        rule.onNodeWithText("Region number 5").assertDoesNotExist() // the options are not what is on screen
        rule.onNodeWithText("Back to options").performClick()
        assertEquals(listOf("dismissDoFailure"), rec.calls)
    }

    @Test fun `a crash from last time is shown on the thread list and can be dismissed`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", crash = "2026-11-29 12:00:00 UTC\nThread: main\njava.lang.RuntimeException: boom"), rec) } }
        rule.onNodeWithText("The app closed unexpectedly last time.").assertIsDisplayed()
        rule.onNodeWithText("java.lang.RuntimeException: boom", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").performClick()
        assertEquals(listOf("dismissCrash"), rec.calls)
    }

    @Test fun `no crash card when nothing crashed`() {
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k"), Recorder()) } }
        rule.onNodeWithText("The app closed unexpectedly last time.").assertDoesNotExist()
    }

    @Test fun `settings has diagnostics to share, copy and clear the log`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k"), rec) } }
        rule.onNodeWithText("with passwords and tokens removed", substring = true).assertExists()
        rule.onNodeWithText("Share log").performClick()
        rule.onNodeWithText("Copy log").performClick()
        rule.onNodeWithText("Clear log").performClick()
        assertEquals(listOf("shareLog", "copyLog", "clearLog"), rec.calls)
    }

    @Test fun `a failed creation offers to share the log`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { DigitalOceanSetupScreen(busyForm(error = "Setup failed.", failed = true, log = listOf("Generating one-time keys")), rec) } }
        rule.onNodeWithText("Share log").performClick()
        assertEquals(listOf("shareLog"), rec.calls)
    }

    @Test fun `the crash card offers to share the log`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", crash = "java.lang.RuntimeException: boom"), rec) } }
        rule.onNodeWithText("Share log").performClick()
        assertEquals(listOf("shareLog"), rec.calls)
    }

    @Test @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h640dp-xxhdpi")
    fun `the delete machine dialog stacks three equal full-width buttons that all fit on a short screen`() {
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), Recorder()) } }
        // on a short screen the machine's row is below the fold, so scroll to it like a person would
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Delete"))
        rule.onNodeWithText("Delete").performClick() // the link on the machine's row
        val labels = listOf("Delete machine", "Only remove from this app", "Keep it")
        labels.forEach { rule.onNodeWithText(it).assertIsDisplayed() } // none is clipped off the dialog
        val bounds = labels.map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        assertEquals("same left edge", 1, bounds.map { it.left }.distinct().size)
        assertEquals("same right edge (full width)", 1, bounds.map { it.right }.distinct().size)
        assertTrue("stacked top to bottom in order", bounds[0].top < bounds[1].top && bounds[1].top < bounds[2].top)
        assertTrue("with no overlap", bounds[0].bottom <= bounds[1].top && bounds[1].bottom <= bounds[2].top)
    }

    @Test fun `keeping the machine closes the dialog without doing anything`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Keep it").performClick()
        rule.onNodeWithText("Delete this machine?").assertDoesNotExist()
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `only removing from the app asks for the plain removal, not the delete`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Only remove from this app").performClick()
        assertEquals(listOf("remove:do1"), rec.calls)
    }

    // ---- renaming threads ----

    private fun openRowMenu(title: String) {
        rule.onNodeWithText(title).performTouchInput { longClick() }
    }

    private fun editableText(): String =
        rule.onNodeWithTag("rename-field").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text

    @Test fun `a thread on the list can be renamed in place, starting from its current name`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
        openRowMenu("Fix the typo")
        rule.onNodeWithText("Rename").performClick()
        assertEquals("Fix the typo", editableText())
        rule.onNodeWithTag("rename-field").performTextReplacement("Release plan")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:Release plan"), rec.calls)
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
    }

    @Test fun `while renaming, the row is the editor and the thread is not opened`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread, thread.copy(id = "t2", title = "Other"))), rec) } }
        openRowMenu("Fix the typo")
        rule.onNodeWithText("Rename").performClick() // the menu item of the held (first) row
        rule.onNodeWithTag("rename-field").assertExists()
        rule.onNodeWithText("Other").assertExists() // the other thread is still listed normally
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `a blank name cannot be saved and cancel changes nothing`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        openRowMenu("Fix the typo")
        rule.onNodeWithText("Rename").performClick()
        rule.onNodeWithTag("rename-field").performTextReplacement("   ")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(rec.calls.isEmpty())
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
        rule.onNodeWithText("Fix the typo").assertExists() // back to the normal row, name unchanged
    }

    @Test fun `a very long name is cut to 80 characters when saved`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        openRowMenu("Fix the typo")
        rule.onNodeWithText("Rename").performClick()
        rule.onNodeWithTag("rename-field").performTextReplacement("x".repeat(150))
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:" + "x".repeat(80)), rec.calls)
    }

    @Test fun `renaming from the chat's options menu renames that thread in place`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ChatScreen(chatState(), rec) } }
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
        rule.onNodeWithContentDescription("Thread options").performClick()
        rule.onNodeWithText("Rename").performClick()
        assertEquals("Fix the typo", editableText())
        rule.onNodeWithTag("rename-field").performTextReplacement("Typos")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:Typos"), rec.calls)
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
    }

    @Test fun `other screens have no rename icon in their header`() {
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k"), Recorder()) } }
        rule.onNodeWithContentDescription("Rename thread").assertDoesNotExist()
    }

    @Test fun `long press on a row shows Rename and Delete without opening the thread, and Delete asks first`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread, thread.copy(id = "t2", title = "Other"))), rec) } }
        rule.onNodeWithText("Rename").assertDoesNotExist()
        openRowMenu("Fix the typo")
        rule.onNodeWithText("Rename").assertIsDisplayed()
        rule.onNodeWithText("Delete").assertIsDisplayed()
        assertTrue("a long press does not open the thread", rec.calls.isEmpty())
        rule.onNodeWithText("Delete").performClick()
        assertTrue("nothing deleted before confirming", rec.calls.isEmpty())
        rule.onNodeWithText("Delete thread?").assertIsDisplayed()
        rule.onAllNodesWithText("Delete").onLast().performClick() // the dialog's button
        assertEquals(listOf("delete:t1"), rec.calls)
    }

    @Test fun `swiping a row left reveals Rename and Delete`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        rule.onNodeWithText("Fix the typo").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Delete").assertIsDisplayed()
        rule.onNodeWithText("Rename").assertIsDisplayed()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Delete thread?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `the model sheet opens from the composer chip and picking a model calls chooseThreadModel`() {
        val rec = Recorder()
        val state = chatState().copy(models = listOf(ModelInfo("glm-5.3"), ModelInfo("qwen3")))
        rule.setContent { KamalTheme { ChatScreen(state, rec) } }
        rule.onNode(hasSetTextAction()).performClick() // the chip shows once the composer is open
        rule.onNodeWithContentDescription("Choose model, now glm-5.3").performClick()
        rule.onNodeWithText("Used for your next messages in this thread.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Current model").assertIsDisplayed()
        rule.onNodeWithText("qwen3").performClick()
        assertEquals(listOf("model:qwen3"), rec.calls)
        rule.onNodeWithText("Used for your next messages in this thread.").assertDoesNotExist()
    }

    private val boxdRegions = listOf(
        BoxdRegion("fra", "Frankfurt", "https://boxd.sh:9443", home = true),
        BoxdRegion("nyc", "New York", "https://nyc.boxd.sh:9443", enabled = false, orgState = "available"),
        BoxdRegion("sgp", "Singapore", "https://sgp.boxd.sh:9443"),
    )

    private fun boxdState(b: BoxdState = BoxdState(connected = true, hasSavedKey = true, regions = boxdRegions)) = UiState(screen = Screen.BoxdSetup, boxd = b)

    @Test fun `boxd asks for the key and connect hands it over`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(UiState(screen = Screen.BoxdSetup), rec) } }
        rule.onNodeWithText("API keys", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Connect").assertIsNotEnabled()
        rule.onNode(hasSetTextAction() and hasText("boxd API key")).performTextReplacement("bxd_abc")
        rule.onNodeWithText("Connect").performClick()
        assertEquals(listOf("connectBoxd:bxd_abc"), rec.calls)
    }

    @Test fun `a saved boxd key can be forgotten`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(UiState(screen = Screen.BoxdSetup, boxd = BoxdState(hasSavedKey = true)), rec) } }
        rule.onNodeWithText("Forget the saved key").performClick()
        assertEquals(listOf("forgetBoxdKey"), rec.calls)
    }

    @Test fun `a region the org has not enabled is shown but cannot be chosen`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), rec) } }
        rule.onNodeWithText("Frankfurt (fra)  ✓").assertIsDisplayed()
        rule.onNodeWithText("Ask an org admin to enable it").assertIsDisplayed()
        rule.onNodeWithTag("region-nyc").performClick()
        rule.onNodeWithText("Frankfurt (fra)  ✓").assertIsDisplayed()
        rule.onNodeWithTag("region-sgp").performClick()
        rule.onNodeWithText("Singapore (sgp)  ✓").assertIsDisplayed()
    }

    @Test fun `creating a boxd machine confirms the billing and passes region, size and name`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), rec) } }
        rule.onNodeWithText("2 vCPU, 8 GB RAM  ✓").assertIsDisplayed()
        rule.onNodeWithTag("size-4").performClick()
        rule.onNodeWithText("4 vCPU, 16 GB RAM  ✓").assertIsDisplayed()
        rule.onNodeWithTag("region-sgp").performClick()
        rule.onNode(hasSetTextAction() and hasText("Name")).performTextReplacement("my-box")
        rule.onNodeWithText("Create machine").performClick()
        assertTrue("nothing before the confirmation", rec.calls.isEmpty())
        rule.onNodeWithText("per second", substring = true).assertIsDisplayed()
        rule.onNodeWithText("cannot read boxd's rates", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Create").performClick()
        assertEquals(listOf("createBoxd:my-box:sgp:4"), rec.calls)
    }

    @Test fun `an invalid boxd name disables create`() {
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), Recorder()) } }
        rule.onNode(hasSetTextAction() and hasText("Name")).performTextReplacement("My_Box")
        rule.onNodeWithText("Create machine").assertIsNotEnabled()
    }

    @Test fun `boxd shows progress with a cancel while creating`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(BoxdState(connected = true, creating = true, log = listOf("Creating the machine at boxd"))), rec) } }
        rule.onNodeWithText("Creating the machine at boxd").assertIsDisplayed()
        rule.onNodeWithText("Cancel and delete the machine").performClick()
        assertEquals(listOf("cancelBoxd"), rec.calls)
    }

    @Test fun `a failed boxd setup keeps the log and error and goes back`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(BoxdState(connected = true, failed = true, error = "boxd refused it.", log = listOf("step one"))), rec) } }
        rule.onNodeWithText("boxd refused it.").assertIsDisplayed()
        rule.onNodeWithText("step one").assertIsDisplayed()
        rule.onAllNodesWithText("Back").onLast().performClick()
        assertEquals(listOf("dismissBoxdFailure"), rec.calls)
    }

    @Test fun `a finished boxd setup says it is ready`() {
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(BoxdState(connected = true, finished = true)), Recorder()) } }
        rule.onNodeWithText("The machine is ready", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
    }

    private val boxdMachine = machine.copy(id = "bx1", name = "Box one", provider = "boxd", providerId = "m-1", region = "fra", workspaceRoot = "/home/boxd/kamal")

    @Test fun `settings opens boxd setup and shows a boxd machine by region and folder`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(boxdMachine)), rec) } }
        rule.onNodeWithText("boxd · fra  ·  /home/boxd/kamal").assertIsDisplayed()
        rule.onNodeWithText("Create a boxd machine").performClick()
        assertEquals(listOf("openBoxd"), rec.calls)
    }

    @Test fun `deleting a boxd machine says it is deleted at boxd`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(boxdMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("deleted at boxd along with everything on it", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Delete machine").performClick()
        assertEquals(listOf("deleteMachine:bx1"), rec.calls)
    }

    @Test fun `a leftover boxd machine can be deleted from settings`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { SettingsScreen(UiState(apiKey = "k", orphanBoxd = listOf(BoxdOrphan("m-9", "nyc"))), rec) } }
        rule.onNodeWithText("Leftover machine (boxd m-9, nyc)").assertIsDisplayed()
        rule.onNodeWithText("Delete now").performClick()
        assertEquals(listOf("deleteBoxdOrphan:m-9"), rec.calls)
    }

    @Test fun `home region is preselected, and a disabled home falls back with a note`() {
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), Recorder()) } }
        rule.onNodeWithText("Frankfurt (fra)  ✓").assertIsDisplayed()
        rule.onAllNodesWithText("home region is not enabled", substring = true).assertCountEquals(0)
    }

    @Test fun `a disabled home region preselects the first enabled one and says so`() {
        val regions = listOf(boxdRegions[0].copy(enabled = false, orgState = "available"), boxdRegions[2])
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(BoxdState(connected = true, regions = regions)), Recorder()) } }
        rule.onNodeWithText("Singapore (sgp)  ✓").assertIsDisplayed()
        rule.onNodeWithText("home region is not enabled", substring = true).assertIsDisplayed()
    }

    @Test fun `re-emitting the same regions keeps the chosen region`() {
        var state by mutableStateOf(boxdState())
        rule.setContent { KamalTheme { BoxdSetupScreen(state, Recorder()) } }
        rule.onNodeWithTag("region-sgp").performClick()
        state = boxdState(BoxdState(connected = true, hasSavedKey = true, regions = boxdRegions.map { it.copy() }, log = listOf("x")))
        rule.waitForIdle()
        rule.onNodeWithText("Singapore (sgp)  ✓").assertIsDisplayed()
    }

    @Test fun `a disabled region explains itself to accessibility`() {
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), Recorder()) } }
        rule.onNodeWithTag("region-nyc").assertIsNotEnabled()
        rule.onNodeWithTag("region-nyc").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Ask an org admin to enable it"))
    }

    @Test fun `two quick taps on Create make one request`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), rec) } }
        rule.onNodeWithText("Create machine").performClick()
        val confirm = rule.onNodeWithTag("boxd-confirm")
        confirm.performClick()
        runCatching { confirm.performClick() }
        assertEquals(listOf("createBoxd:kamal:fra:2"), rec.calls)
    }

    @Test fun `the name is trimmed on submit, not while typing`() {
        val rec = Recorder()
        rule.setContent { KamalTheme { BoxdSetupScreen(boxdState(), rec) } }
        rule.onNode(hasSetTextAction() and hasText("Name")).performTextReplacement("my-box ")
        rule.onNodeWithText("Create machine").performClick()
        rule.onNodeWithTag("boxd-confirm").performClick()
        assertEquals(listOf("createBoxd:my-box:fra:2"), rec.calls)
    }

    @Test fun `settings shows the region name when known and has tagged touch targets`() {
        val rec = Recorder()
        val st = UiState(apiKey = "k", environments = listOf(boxdMachine), orphanBoxd = listOf(BoxdOrphan("m-9", "nyc")),
            boxd = BoxdState(regions = boxdRegions))
        rule.setContent { KamalTheme { SettingsScreen(st, rec) } }
        rule.onNodeWithText("boxd · Frankfurt  ·  /home/boxd/kamal").assertIsDisplayed()
        rule.onNodeWithText("Leftover machine (boxd m-9, New York)").assertIsDisplayed()
        rule.onNodeWithTag("orphan-boxd-delete-m-9").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithTag("env-delete-bx1").assertHeightIsAtLeast(48.dp)
        assertEquals(listOf("deleteBoxdOrphan:m-9"), rec.calls)
    }

    // --- the message box and the keyboard ---

    /** Counts how often the app asks for the keyboard; Robolectric has no real one. */
    private class FakeKeyboard : SoftwareKeyboardController {
        var shown = 0
        override fun show() { shown++ }
        override fun hide() {}
    }

    private fun composerWith(keyboard: FakeKeyboard, text: () -> String, locked: () -> Boolean, onSend: () -> Unit = {}) = rule.setContent {
        KamalTheme {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                Composer(value = text(), onValueChange = {}, onSend = onSend, onStop = {}, running = false, locked = locked(), model = "glm", onModelClick = {})
            }
        }
    }

    @Test fun `tapping the message box asks for the keyboard every time, even when it already has focus`() {
        val keyboard = FakeKeyboard()
        composerWith(keyboard, { "" }, { false })
        rule.onNode(hasSetTextAction()).performClick().assertIsFocused()
        val first = keyboard.shown
        assertTrue("the first tap shows the keyboard", first >= 1)
        // The keyboard was dismissed (back button) but the field kept focus: tapping must bring it back.
        rule.onNode(hasSetTextAction()).performClick().assertIsFocused()
        assertTrue("a tap on a focused box must show the keyboard again", keyboard.shown > first)
    }

    @Test fun `an approval locking the composer does not take its focus away`() {
        val keyboard = FakeKeyboard()
        var locked by mutableStateOf(false)
        composerWith(keyboard, { "" }, { locked })
        rule.onNodeWithTag("composer-field").performClick().assertIsFocused()
        locked = true
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").assertIsFocused() // a disabled field would lose focus and the keyboard
        locked = false
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").assertIsFocused()
    }

    @Test fun `after an approval the message box takes taps and typing again`() {
        val keyboard = FakeKeyboard()
        var locked by mutableStateOf(true)
        var text by mutableStateOf("")
        rule.setContent {
            KamalTheme {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    Composer(value = text, onValueChange = { text = it }, onSend = {}, onStop = {}, running = false, locked = locked, model = "glm", onModelClick = {})
                }
            }
        }
        val before = keyboard.shown
        rule.onNodeWithTag("composer-field").performClick() // locked: taps are ignored, nothing opens
        assertEquals(before, keyboard.shown)
        locked = false
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").performClick().assertIsFocused()
        assertTrue(keyboard.shown > before)
        rule.onNodeWithTag("composer-field").performTextInput("go on")
        assertEquals("go on", text)
    }

    @Test fun `in a chat the message box keeps working across a first message, a run and an approval`() {
        var state by mutableStateOf(chatState())
        val rec = Recorder()
        val keyboard = FakeKeyboard()
        rule.setContent { KamalTheme { CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) { ChatScreen(state, rec) } } }
        rule.onNode(hasSetTextAction()).performTextInput("first message")
        rule.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("send:first message"), rec.calls)
        state = chatState(items = listOf(ChatItem.User(1, "first message")), running = true) // the run starts
        rule.waitForIdle()
        state = chatState(items = listOf(ChatItem.User(1, "first message")), running = true, pending = PendingApproval("run_command", "ls")) // it asks
        rule.waitForIdle()
        state = chatState(items = listOf(ChatItem.User(1, "first message")), running = true) // approved
        rule.waitForIdle()
        val before = keyboard.shown
        rule.onNode(hasSetTextAction()).performClick().assertIsFocused()
        assertTrue("the message box must open the keyboard after the first message", keyboard.shown > before)
        rule.onNode(hasSetTextAction()).performTextInput("second message")
        rule.onNode(hasSetTextAction()).assertTextContains("second message")
    }

    // --- every way in and out of the message box ---

    private inner class BoxHarness(initial: String = "") {
        val keyboard = FakeKeyboard()
        var text by mutableStateOf(initial)
        var locked by mutableStateOf(false)
        val calls = mutableListOf<String>()
        lateinit var focus: FocusManager
        init {
            rule.setContent {
                KamalTheme {
                    CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                        focus = LocalFocusManager.current
                        Composer(
                            value = text, onValueChange = { text = it }, onSend = { calls += "send" }, onStop = {}, running = false,
                            locked = locked, model = "glm", onModelClick = { calls += "model" },
                        )
                    }
                }
            }
        }
        /** The person taps somewhere else: focus leaves the field (and the keyboard goes with it). */
        fun clickOut() { rule.runOnIdle { focus.clearFocus() }; rule.waitForIdle() }
        fun tapBox(x: Float, y: Float) = rule.onNodeWithTag("composer").performTouchInput { click(Offset(x, y)) }
        fun tapAt(where: String) = rule.onNodeWithTag("composer").performTouchInput {
            val gap = run {
                // between the model chip and the Send button, which is the empty part of the bottom row
                val chip = rule.onNodeWithContentDescription("Choose model, now glm", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val send = rule.onNodeWithContentDescription("Send", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val box = rule.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
                Offset((chip.right + send.left) / 2 - box.left, (chip.top + chip.bottom) / 2 - box.top)
            }
            click(when (where) {
                "left edge" -> Offset(6f, height / 2f)
                "top edge" -> Offset(width / 2f, 6f)
                "bottom edge" -> Offset(width / 2f, height - 6f)
                "gap beside the model chip" -> gap
                else -> error(where)
            })
        }
        fun field() = rule.onNodeWithTag("composer-field")
    }

    @Test fun `every part of the message box opens the keyboard, not just the text row`() {
        val h = BoxHarness("draft") // text in the box: the open layout, with the model chip row
        for (where in listOf("left edge", "top edge", "bottom edge", "gap beside the model chip")) {
            h.clickOut()
            h.field().assertIsNotFocused()
            val before = h.keyboard.shown
            h.tapAt(where)
            rule.waitForIdle()
            h.field().assertIsFocused()
            assertTrue("tapping the $where must open the keyboard", h.keyboard.shown > before)
        }
    }

    @Test fun `click out then click in opens the keyboard again, every time`() {
        val h = BoxHarness()
        repeat(3) { round ->
            h.clickOut()
            val before = h.keyboard.shown
            h.field().performClick()
            rule.waitForIdle()
            h.field().assertIsFocused()
            assertTrue("round ${round + 1}: the keyboard must open after clicking out and in", h.keyboard.shown > before)
        }
    }

    @Test fun `the empty collapsed box opens the keyboard from its edges too`() {
        val h = BoxHarness() // nothing typed and not focused: the small collapsed layout
        h.field().assertIsNotFocused()
        val before = h.keyboard.shown
        h.tapBox(6f, 20f)
        rule.waitForIdle()
        h.field().assertIsFocused()
        assertTrue(h.keyboard.shown > before)
    }

    @Test fun `the model chip and Send keep their own taps and do not open the keyboard`() {
        val h = BoxHarness("draft")
        h.clickOut()
        val before = h.keyboard.shown
        rule.onNodeWithContentDescription("Choose model, now glm").performClick()
        rule.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("model", "send"), h.calls)
        assertEquals("the buttons must not also open the keyboard", before, h.keyboard.shown)
    }

    @Test fun `a locked message box ignores taps anywhere and keeps its focus`() {
        val h = BoxHarness("draft")
        h.field().performClick()
        rule.waitForIdle()
        h.locked = true
        rule.waitForIdle()
        val before = h.keyboard.shown
        h.tapAt("left edge"); h.tapAt("top edge")
        assertEquals(before, h.keyboard.shown)
        h.field().assertIsFocused()
        h.locked = false
        rule.waitForIdle()
        h.clickOut()
        h.tapAt("left edge")
        rule.waitForIdle()
        h.field().assertIsFocused()
    }

    @Test fun `typing still works after clicking out and in`() {
        val h = BoxHarness()
        h.field().performTextInput("one")
        h.clickOut()
        h.field().performClick()
        h.field().performTextInput(" two")
        assertEquals("one two", h.text)
    }

    @Test fun `after the screen is recreated (rotation) the message box still opens the keyboard`() {
        val restore = StateRestorationTester(rule)
        val keyboard = FakeKeyboard()
        restore.setContent { KamalTheme { CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) { ChatScreen(chatState(), Recorder()) } } }
        rule.onNode(hasSetTextAction()).performTextInput("half a thought")
        restore.emulateSavedInstanceStateRestore() // what a rotation does: state comes back, focus does not
        rule.waitForIdle()
        val before = keyboard.shown
        rule.onNodeWithTag("composer").performTouchInput { click(Offset(6f, height / 2f)) }
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").assertIsFocused()
        assertTrue("the keyboard must open after a recreate", keyboard.shown > before)
    }

    @Test fun `in a chat, clicking out and in after the first message opens the keyboard`() {
        val keyboard = FakeKeyboard()
        var focus: FocusManager? = null
        rule.setContent {
            KamalTheme {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    focus = LocalFocusManager.current
                    ChatScreen(chatState(items = listOf(ChatItem.User(1, "hi"))), Recorder())
                }
            }
        }
        rule.onNodeWithTag("composer-field").performClick()
        rule.waitForIdle()
        rule.runOnIdle { focus!!.clearFocus() }
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").assertIsNotFocused()
        val before = keyboard.shown
        rule.onNodeWithTag("composer").performTouchInput { click(Offset(6f, height / 2f)) }
        rule.waitForIdle()
        rule.onNodeWithTag("composer-field").assertIsFocused()
        assertTrue(keyboard.shown > before)
    }
}
