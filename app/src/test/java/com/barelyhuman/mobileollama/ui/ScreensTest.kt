package com.barelyhuman.mobileollama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.ToolStatus
import com.barelyhuman.mobileollama.agent.thread.ThreadMeta
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.bootstrap.digitalocean.DoRegion
import com.barelyhuman.mobileollama.bootstrap.digitalocean.DoSize
import com.barelyhuman.mobileollama.data.RemoteEnvironment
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
    override fun openChatModelPicker() { calls += "openModelPicker" }
    override fun closeChatModelPicker() { calls += "closeModelPicker" }
    override fun setThreadModel(model: String) { calls += "setModel:$model" }
    override fun refreshModels() { calls += "refreshModels" }
    override fun renameThread(id: String, title: String) { calls += "rename:$id:$title" }
    override fun openDigitalOcean() { calls += "openDigitalOcean" }
    override fun connectDigitalOcean(token: String) { calls += "connectDo:$token" }
    override fun deleteMachine(id: String) { calls += "deleteMachine:$id" }
    override fun dismissDigitalOceanFailure() { calls += "dismissDoFailure" }
    override fun dismissCrash() { calls += "dismissCrash" }
    override fun shareLog() { calls += "shareLog" }
    override fun copyLog() { calls += "copyLog" }
    override fun clearLog() { calls += "clearLog" }
    override fun cancelDigitalOceanSetup() { calls += "cancelDo" }
    override fun createDigitalOceanMachine(name: String, region: String, size: String) { created = Triple(name, region, size) }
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
        rule.onNodeWithText("Use my own server (SSH)").performClick()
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
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Create a DigitalOcean machine").performClick()
        rule.onNodeWithText("Use my own server (SSH)").assertIsDisplayed()
        rule.onNodeWithText("https://203.0.113.7:8443  ·  about \$12/month at DigitalOcean").assertIsDisplayed()
        assertEquals(listOf("openDigitalOcean"), rec.calls)
    }

    @Test fun `a cloud machine is deleted only after an explicit confirmation that mentions the charges stopping`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        assertTrue("nothing yet", rec.calls.isEmpty())
        rule.onNodeWithText("its charges stop", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Only remove from this app").assertIsDisplayed()
        rule.onNodeWithText("Delete machine").performClick()
        assertEquals(listOf("deleteMachine:do1"), rec.calls)
    }

    @Test fun `without a token the screen asks for one with the permissions it needs`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(UiState(screen = Screen.DigitalOceanSetup), rec) } }
        rule.onNodeWithText("droplet create, read and delete", substring = true).assertIsDisplayed()
        rule.onNodeWithText("snapshots and VPCs", substring = true).assertIsDisplayed()
        rule.onNode(hasSetTextAction() and hasText("DigitalOcean API token")).performTextReplacement("dop_v1_abc")
        rule.onNodeWithText("dop_v1_abc").assertDoesNotExist() // masked
        rule.onNodeWithText("Connect").performClick()
        assertEquals(listOf("connectDo:dop_v1_abc"), rec.calls)
    }

    @Test fun `choosing a size shows its price and creating needs a confirmation that states the cost`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(connected(), rec) } }
        // the cheapest suitable size starts selected (its row carries a check mark), and every option shows its price
        rule.onNodeWithText("1 vCPU, 2 GB RAM, 50 GB disk", substring = true).assertExists()
        rule.onNodeWithText("\$12.00/month (\$0.018/hour)").assertExists()
        rule.onNodeWithText("\$24.00/month (\$0.036/hour)").assertExists()
        rule.onNodeWithText("2 vCPU, 4 GB RAM, 80 GB disk", substring = true).performClick()
        rule.onNodeWithText("Create machine (\$24/month)").performClick()
        assertTrue("nothing is created before confirming", rec.created == null)
        rule.onNodeWithText("DigitalOcean will charge your account", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Create").performClick()
        assertEquals(Triple("mobile-ollama", "nyc3", "s-2vcpu-4gb"), rec.created)
    }

    @Test fun `sizes too small for builds are not offered`() {
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(connected(), Recorder()) } }
        rule.onNodeWithText("1 vCPU, 1 GB RAM, 25 GB disk", substring = true).assertDoesNotExist()
    }

    @Test fun `while creating there is progress and a way to cancel that deletes the machine`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(connected(creating = true, log = listOf("Creating the machine at DigitalOcean")), rec) } }
        rule.onNodeWithText("Creating the machine at DigitalOcean").assertIsDisplayed()
        rule.onNodeWithText("Cancel and delete the machine").performClick()
        assertEquals(listOf("cancelDo"), rec.calls)
    }

    @Test fun `when it is done the person is told what to do next`() {
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(connected(finished = true), Recorder()) } }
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
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(busyForm(error = "The saved DigitalOcean token could not be read."), Recorder()) } }
        rule.onNodeWithText("The saved DigitalOcean token could not be read.").assertIsDisplayed()
    }

    @Test @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h700dp-xxhdpi")
    fun `after a failed creation the error and the log stay on screen with a way back`() {
        val rec = Recorder()
        val state = busyForm(error = "Could not log in to the new machine within 8 minutes (Connection refused).", failed = true,
            log = listOf("Generating one-time keys", "Machine created (droplet 77); waiting for it to start"))
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(state, rec) } }
        rule.onNodeWithText("Could not log in to the new machine", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Machine created (droplet 77); waiting for it to start").assertIsDisplayed()
        rule.onNodeWithText("Region number 5").assertDoesNotExist() // the options are not what is on screen
        rule.onNodeWithText("Back to options").performClick()
        assertEquals(listOf("dismissDoFailure"), rec.calls)
    }

    @Test fun `a crash from last time is shown on the thread list and can be dismissed`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", crash = "2026-11-29 12:00:00 UTC\nThread: main\njava.lang.RuntimeException: boom"), rec) } }
        rule.onNodeWithText("The app closed unexpectedly last time.").assertIsDisplayed()
        rule.onNodeWithText("java.lang.RuntimeException: boom", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").performClick()
        assertEquals(listOf("dismissCrash"), rec.calls)
    }

    @Test fun `no crash card when nothing crashed`() {
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k"), Recorder()) } }
        rule.onNodeWithText("The app closed unexpectedly last time.").assertDoesNotExist()
    }

    @Test fun `settings has diagnostics to share, copy and clear the log`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k"), rec) } }
        rule.onNodeWithText("with passwords and tokens removed", substring = true).assertExists()
        rule.onNodeWithText("Share log").performClick()
        rule.onNodeWithText("Copy log").performClick()
        rule.onNodeWithText("Clear log").performClick()
        assertEquals(listOf("shareLog", "copyLog", "clearLog"), rec.calls)
    }

    @Test fun `a failed creation offers to share the log`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { DigitalOceanSetupScreen(busyForm(error = "Setup failed.", failed = true, log = listOf("Generating one-time keys")), rec) } }
        rule.onNodeWithText("Share log").performClick()
        assertEquals(listOf("shareLog"), rec.calls)
    }

    @Test fun `the crash card offers to share the log`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", crash = "java.lang.RuntimeException: boom"), rec) } }
        rule.onNodeWithText("Share log").performClick()
        assertEquals(listOf("shareLog"), rec.calls)
    }

    @Test @org.robolectric.annotation.Config(sdk = [34], qualifiers = "w411dp-h640dp-xxhdpi")
    fun `the delete machine dialog stacks three equal full-width buttons that all fit on a short screen`() {
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), Recorder()) } }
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
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Keep it").performClick()
        rule.onNodeWithText("Delete this machine?").assertDoesNotExist()
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `only removing from the app asks for the plain removal, not the delete`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", environments = listOf(doMachine)), rec) } }
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Only remove from this app").performClick()
        assertEquals(listOf("remove:do1"), rec.calls)
    }

    // ---- renaming threads ----

    private fun editableText(): String =
        rule.onNodeWithTag("rename-field").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text

    @Test fun `a thread on the list can be renamed in place, starting from its current name`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
        rule.onNodeWithText("Rename").performClick()
        assertEquals("Fix the typo", editableText())
        rule.onNodeWithTag("rename-field").performTextReplacement("Release plan")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:Release plan"), rec.calls)
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
    }

    @Test fun `while renaming, the row is the editor and the thread is not opened`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread, thread.copy(id = "t2", title = "Other"))), rec) } }
        rule.onAllNodesWithText("Rename")[0].performClick() // the first row's link
        rule.onNodeWithTag("rename-field").assertExists()
        rule.onNodeWithText("Other").assertExists() // the other thread is still listed normally
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `a blank name cannot be saved and cancel changes nothing`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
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
        rule.setContent { MobileOllamaTheme { ThreadListScreen(UiState(apiKey = "k", threads = listOf(thread)), rec) } }
        rule.onNodeWithText("Rename").performClick()
        rule.onNodeWithTag("rename-field").performTextReplacement("x".repeat(150))
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:" + "x".repeat(80)), rec.calls)
    }

    @Test fun `tapping the title inside a chat renames that thread in place`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(chatState(), rec) } }
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
        rule.onNodeWithContentDescription("Rename thread").performClick()
        assertEquals("Fix the typo", editableText())
        rule.onNodeWithTag("rename-field").performTextReplacement("Typos")
        rule.onNodeWithText("Save").performClick()
        assertEquals(listOf("rename:t1:Typos"), rec.calls)
        rule.onNodeWithTag("rename-field").assertDoesNotExist()
    }

    @Test fun `other screens have no rename icon in their header`() {
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k"), Recorder()) } }
        rule.onNodeWithContentDescription("Rename thread").assertDoesNotExist()
    }

    // ---- choosing a model ----

    private val glm = ModelInfo("glm-5.2", 755_000_000_000, listOf("completion", "tools", "thinking"))
    private val classifier = ModelInfo("clef:27b", 55_000_000_000, listOf("decision", "vision"))
    private val unknown = ModelInfo("old-server-model")

    private fun picking(
        models: List<ModelInfo> = listOf(glm, classifier, unknown),
        open: Boolean = true, running: Boolean = false, error: String? = null, loading: Boolean = false,
    ) = UiState(
        screen = Screen.Chat, apiKey = "k", models = models, chatModelPickerOpen = open, running = running,
        modelsError = error, loadingModels = loading,
        chat = ChatState("t1", "Fix the typo", "glm-5.2", emptyList(), ""),
    )

    @Test fun `the model in a chat's header opens the picker, and the title still renames`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(open = false), rec) } }
        rule.onNodeWithText("glm-5.2 ▾ · This phone").performClick()
        assertEquals(listOf("openModelPicker"), rec.calls)
        rule.onNodeWithTag("rename-field").assertDoesNotExist() // tapping the model is not tapping the title
        rule.onNodeWithContentDescription("Rename thread").performClick()
        rule.onNodeWithTag("rename-field").assertExists()
    }

    @Test fun `the picker lists the models, marks the current one and picks another`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(), rec) } }
        rule.onNodeWithText("glm-5.2").assertExists()
        rule.onNodeWithText("755 GB").assertExists()
        rule.onNodeWithText("✓").assertExists() // exactly the current model
        rule.onNodeWithText("old-server-model").performClick()
        assertEquals(listOf("setModel:old-server-model"), rec.calls)
    }

    @Test fun `a model that lists capabilities without tools is shown but cannot be picked`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(), rec) } }
        rule.onNodeWithText("no tool support").assertExists()
        rule.onNodeWithText("clef:27b").assertIsNotEnabled()
        rule.onNodeWithText("old-server-model").assertIsEnabled() // no capability list means unknown, not unsupported
        rule.onNodeWithText("glm-5.2").assertIsEnabled()
        rule.onNodeWithText("clef:27b", useUnmergedTree = true).performClick()
        assertTrue("a disabled row does nothing", rec.calls.isEmpty())
    }

    @Test fun `custom lets you type a model name right in the picker`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(), rec) } }
        rule.onNodeWithTag("custom-model-field").assertDoesNotExist()
        rule.onNodeWithText("Custom…").performClick()
        rule.onNodeWithTag("custom-model-field").performTextInput("  my-model:7b ")
        rule.onNodeWithText("Use").performClick()
        assertEquals(listOf("setModel:my-model:7b"), rec.calls)
    }

    @Test fun `an invalid custom name explains the rule and cannot be used`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(), rec) } }
        rule.onNodeWithText("Custom…").performClick()
        rule.onNodeWithText("Use").assertIsNotEnabled() // empty
        rule.onNodeWithTag("custom-model-field").performTextInput("not valid!")
        rule.onNodeWithText("Model names use letters, digits and . _ : / @ + -").assertExists()
        rule.onNodeWithText("Use").assertIsNotEnabled()
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `an empty or failed list still offers retry and custom`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(models = emptyList()), rec) } }
        rule.onNodeWithText("No models listed.").assertExists()
        rule.onNodeWithText("Retry").performClick()
        rule.onNodeWithText("Custom…").assertExists()
        assertEquals(listOf("refreshModels"), rec.calls)
    }

    @Test fun `a load error is shown with retry and does not hide the models already there`() {
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(error = "offline"), Recorder()) } }
        rule.onNodeWithText("offline").assertExists()
        rule.onNodeWithText("Retry").assertExists()
        rule.onNodeWithText("glm-5.2").assertExists()
    }

    @Test fun `while loading the picker says so`() {
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(models = emptyList(), loading = true), Recorder()) } }
        rule.onNodeWithText("Loading models…").assertExists()
        rule.onNodeWithText("No models listed.").assertDoesNotExist()
    }

    @Test fun `during a reply the picker is disabled and says why`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(running = true), rec) } }
        rule.onNodeWithText("Wait for the current reply to finish before switching models.").assertExists()
        rule.onNodeWithText("old-server-model").assertIsNotEnabled()
        rule.onNodeWithText("Custom…").assertIsNotEnabled()
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun `close hides the picker`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { ChatScreen(picking(), rec) } }
        rule.onNodeWithText("Close").performClick()
        assertEquals(listOf("closeModelPicker"), rec.calls)
    }

    // ---- the default model in Settings ----

    @Test fun `settings shows the default as a picker row, not a text box, and blank means ask each time`() {
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", models = listOf(glm)), Recorder()) } }
        rule.onNodeWithText("Ask me each time").assertExists()
        rule.onNodeWithText("For new threads").assertExists()
        rule.onNodeWithText("Model for new threads").assertDoesNotExist() // the old free-text field is gone
    }

    @Test fun `picking a default model in settings is what Save sends`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", models = listOf(glm, classifier)), rec) } }
        rule.onNodeWithText("Ask me each time").performClick()
        rule.onNodeWithText("glm-5.2").performClick()
        rule.onNodeWithText("glm-5.2").assertExists() // now the summary
        rule.onNodeWithText("Save").performClick()
        assertEquals("glm-5.2", rec.saved!!.first.defaultModel)
    }

    @Test fun `a custom default typed in settings is saved`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", models = listOf(glm)), rec) } }
        rule.onNodeWithText("Ask me each time").performClick()
        rule.onNodeWithText("Custom…").performClick()
        rule.onNodeWithTag("custom-model-field").performTextInput("llama3.3:70b")
        rule.onNodeWithText("Use").performClick()
        rule.onNodeWithText("Save").performClick()
        assertEquals("llama3.3:70b", rec.saved!!.first.defaultModel)
    }

    @Test fun `choosing ask me each time clears the default`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", models = listOf(glm), settings = AppSettings(defaultModel = "glm-5.2")), rec) } }
        rule.onNodeWithText("glm-5.2").performClick() // the summary row opens the picker
        rule.onNodeWithText("Ask me each time").performClick()
        rule.onNodeWithText("Save").performClick()
        assertEquals("", rec.saved!!.first.defaultModel)
    }

    @Test fun `opening the settings picker with no models loads them, and a custom current model is shown as such`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", settings = AppSettings(defaultModel = "mine:1b")), rec) } }
        rule.onNodeWithText("mine:1b").performClick() // the summary row
        assertEquals(listOf("refreshModels"), rec.calls)
        rule.onNodeWithText("custom").assertExists()
        rule.onNodeWithText("✓").assertExists()
    }

    @Test fun `a model without tools cannot become the default`() {
        val rec = Recorder()
        rule.setContent { MobileOllamaTheme { SettingsScreen(UiState(apiKey = "k", models = listOf(glm, classifier)), rec) } }
        rule.onNodeWithText("Ask me each time").performClick()
        rule.onNodeWithText("clef:27b").assertIsNotEnabled()
    }
}

