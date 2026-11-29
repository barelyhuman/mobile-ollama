package com.barelyhuman.mobileollama.ui

import com.barelyhuman.mobileollama.agent.AppSettings
import com.barelyhuman.mobileollama.agent.ChatItem
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.ModelInfo
import com.barelyhuman.mobileollama.agent.ToolStatus
import com.barelyhuman.mobileollama.agent.eval.ScriptedModel
import com.barelyhuman.mobileollama.agent.eval.callMessage
import com.barelyhuman.mobileollama.agent.eval.toolCall
import com.barelyhuman.mobileollama.agent.thread.FileThreadStore
import com.barelyhuman.mobileollama.data.Backend
import com.barelyhuman.mobileollama.data.InMemorySecretStore
import com.barelyhuman.mobileollama.data.InMemorySettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val cloud = Backend("https://ollama.com")
    private val scripts = ArrayDeque<List<Message>>()
    private var models: List<ModelInfo> = listOf(ModelInfo("zeta"), ModelInfo("alpha"))
    private lateinit var threads: FileThreadStore
    private lateinit var settings: InMemorySettingsStore
    private lateinit var secrets: InMemorySecretStore

    @After fun tearDown() = Dispatchers.resetMain()

    /** Builds a ViewModel on a fresh app, or on the same stores as before (a "restart") when called again. */
    private fun TestScope.newVm(
        withKey: Boolean = true,
        initial: AppSettings = AppSettings(defaultModel = "test-model"),
    ): AppViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        if (!::threads.isInitialized) threads = FileThreadStore(File(tmp.root, "threads"))
        if (!::settings.isInitialized) settings = InMemorySettingsStore(initial)
        if (!::secrets.isInitialized) secrets = InMemorySecretStore().also { if (withKey) it.put(cloud.secretName, "k") }
        val deps = AppDeps(
            threads = threads, settings = settings, secrets = secrets,
            modelFactory = { _, _, _ -> ScriptedModel(scripts.removeFirst()) as ModelClient },
            listModels = { _, _ -> models },
        )
        return AppViewModel(deps, dispatcher)
    }

    private fun write(path: String, content: String) = callMessage(toolCall("write_file", "path" to path, "content" to content))

    @Test fun `without a key a new thread sends you to settings`() = runTest {
        val vm = newVm(withKey = false)
        assertTrue(vm.state.value.needsKey)
        vm.newThread()
        assertEquals(Screen.Settings, vm.state.value.screen)
        assertTrue(vm.state.value.settingsMessage!!.contains("API key"))
        assertTrue(threads.list().isEmpty())
    }

    @Test fun `saved settings and key survive a restart and are checked first`() = runTest {
        val vm = newVm(withKey = false)
        vm.openSettings()
        vm.saveSettings(AppSettings(baseUrl = "ollama.com"), "k")
        assertEquals(Screen.Settings, vm.state.value.screen)
        assertTrue(vm.state.value.settingsMessage!!.contains("http"))
        vm.saveSettings(AppSettings(baseUrl = "https://ollama.com", defaultModel = "glm", numCtx = 8192), " secret ")
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertFalse(vm.state.value.needsKey)

        val restarted = newVm()
        assertEquals("glm", restarted.state.value.settings.defaultModel)
        assertEquals(8192, restarted.state.value.settings.numCtx)
        assertEquals("secret", restarted.state.value.apiKey)
    }

    @Test fun `keys are only accepted over https and never saved otherwise`() = runTest {
        val vm = newVm(withKey = false)
        vm.saveSettings(AppSettings(baseUrl = "http://192.168.1.5:11434"), "k")
        assertEquals("API keys are only sent over https://", vm.state.value.settingsMessage)
        assertNull(secrets.get(Backend("http://192.168.1.5:11434").secretName))
        vm.saveSettings(AppSettings(baseUrl = "http://192.168.1.5:11434"), "")
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertFalse(vm.state.value.needsKey)
    }

    @Test fun `test connection lists models`() = runTest {
        val vm = newVm()
        vm.openSettings()
        vm.testConnection(AppSettings(), "k")
        advanceUntilIdle()
        assertEquals(listOf("alpha", "zeta"), vm.state.value.models.map { it.name })
        assertEquals("Connected: 2 models available", vm.state.value.settingsMessage)
    }

    @Test fun `with no default model a picker offers the models`() = runTest {
        val vm = newVm(initial = AppSettings())
        vm.newThread()
        advanceUntilIdle()
        assertTrue(vm.state.value.modelPickerOpen)
        assertEquals(2, vm.state.value.models.size)
        vm.createThread("alpha")
        assertFalse(vm.state.value.modelPickerOpen)
        assertEquals("alpha", vm.state.value.chat!!.model)
        assertEquals(Screen.Chat, vm.state.value.screen)
    }

    @Test fun `a write waits for approval, then lands in this thread's workspace`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("hello.txt", "hi"), Message.assistant("Created hello.txt."))

        vm.send("make hello.txt")
        advanceUntilIdle()
        assertEquals("write_file", vm.state.value.pendingApproval?.toolName)
        assertTrue(vm.state.value.running)
        assertFalse(File(threads.workspace(id), "hello.txt").exists())

        vm.respond(true)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.running)
        assertNull(s.pendingApproval)
        assertEquals("hi", File(threads.workspace(id), "hello.txt").readText())
        val tool = s.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single()
        assertEquals(ToolStatus.Done, tool.status)
        assertEquals("Created hello.txt.", (s.chat!!.items.last() as ChatItem.Assistant).text)
        assertEquals(listOf("user", "assistant", "tool", "assistant"), threads.messages(id).map { it.role })
        assertEquals("make hello.txt", s.chat!!.title)
        assertEquals("make hello.txt", threads.meta(id)!!.title)
    }

    @Test fun `denying a write leaves no file and the agent is told`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("no.txt", "x"), Message.assistant("Understood."))
        vm.send("write it")
        advanceUntilIdle()
        vm.respond(false)
        advanceUntilIdle()
        assertFalse(File(threads.workspace(id), "no.txt").exists())
        assertTrue(threads.messages(id).any { it.role == "tool" && it.content.contains("declined") })
        assertEquals(ToolStatus.Error, vm.state.value.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single().status)
    }

    @Test fun `threads keep separate transcripts, notes and files`() = runTest {
        val vm = newVm()
        vm.newThread()
        val a = vm.state.value.chat!!.threadId
        scripts += listOf(callMessage(toolCall("remember", "note" to "Name is Priya")), Message.assistant("Noted."))
        vm.send("remember my name is Priya")
        advanceUntilIdle()
        assertTrue(vm.state.value.chat!!.notes.contains("Priya"))
        vm.closeChat()

        vm.newThread()
        val b = vm.state.value.chat!!.threadId
        assertTrue(a != b)
        assertEquals("", vm.state.value.chat!!.notes)
        assertTrue(vm.state.value.chat!!.items.isEmpty())
        assertTrue(threads.messages(b).isEmpty())
        vm.closeChat()
        assertEquals(2, vm.state.value.threads.size)

        vm.openThread(a)
        assertTrue(vm.state.value.chat!!.notes.contains("Priya"))
        assertEquals(3, vm.state.value.chat!!.items.size) // user, remember call, reply
        assertEquals(ToolStatus.Done, vm.state.value.chat!!.items.filterIsInstance<ChatItem.ToolCall>().single().status)
    }

    @Test fun `leaving a chat mid-approval stops the run and keeps a valid transcript`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        scripts += listOf(write("late.txt", "x"), Message.assistant("never reached"))
        vm.send("write")
        advanceUntilIdle()
        assertNotNull(vm.state.value.pendingApproval)

        vm.closeChat()
        advanceUntilIdle()
        assertFalse(vm.state.value.running)
        assertNull(vm.state.value.pendingApproval)
        assertFalse(File(threads.workspace(id), "late.txt").exists())
        val saved = threads.messages(id)
        val calls = saved.filter { it.role == "assistant" }.sumOf { it.toolCalls?.size ?: 0 }
        assertEquals(calls, saved.count { it.role == "tool" })
    }

    @Test fun `clearing notes and deleting a thread`() = runTest {
        val vm = newVm()
        vm.newThread()
        val id = vm.state.value.chat!!.threadId
        threads.memory(id).write("- a fact\n")
        vm.openThread(id)
        assertEquals("- a fact\n", vm.state.value.chat!!.notes)
        vm.clearNotes()
        assertEquals("", vm.state.value.chat!!.notes)
        assertEquals("", threads.memory(id).read())
        vm.deleteThread(id)
        assertEquals(Screen.Threads, vm.state.value.screen)
        assertTrue(vm.state.value.threads.isEmpty())
        assertNull(threads.meta(id))
    }
}
