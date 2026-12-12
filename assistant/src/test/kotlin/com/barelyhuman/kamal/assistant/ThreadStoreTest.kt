package com.barelyhuman.kamal.assistant

import com.barelyhuman.kamal.assistant.thread.FileThreadStore
import com.barelyhuman.kamal.assistant.thread.RunState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ThreadStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000L
    private fun store() = FileThreadStore(File(tmp.root, "threads"), clock = { now++ })

    @Test fun `threads are listed newest activity first`() {
        val s = store()
        val a = s.create("m", "https://x", "A")
        val b = s.create("m", "https://x", "B")
        assertEquals(listOf("B", "A"), s.list().map { it.title })
        s.append(a.id, Message.user("hi"))
        assertEquals(listOf("A", "B"), s.list().map { it.title })
        assertEquals(b.id, s.list().last().id.takeIf { it == b.id })
    }

    @Test fun `messages round-trip including tool calls and results`() {
        val s = store()
        val t = s.create("m", "u")
        val call = ToolCall(FunctionCall("read_file", kotlinx.serialization.json.JsonPrimitive("""{"path":"a"}""")))
        val sent = listOf(Message.user("go"), Message.assistant("", listOf(call)), Message.tool("read_file", "1\tx"), Message.assistant("done"))
        sent.forEach { s.append(t.id, it) }
        assertEquals(sent, s.messages(t.id))
    }

    @Test fun `a torn last line from a killed process is skipped`() {
        val s = store()
        val t = s.create("m", "u")
        s.append(t.id, Message.user("one"))
        File(tmp.root, "threads/${t.id}/messages.jsonl").appendText("""{"role":"assistant","content":"cut of""")
        assertEquals(listOf(Message.user("one")), s.messages(t.id))
        s.append(t.id, Message.user("two"))
        assertEquals(listOf("one", "two"), s.messages(t.id).map { it.content })
    }

    @Test fun `threads do not share transcript, notes or workspace`() = runTest {
        val s = store()
        val a = s.create("m", "u", "A")
        val b = s.create("m", "u", "B")
        s.append(a.id, Message.user("only in A"))
        s.memory(a.id).write("- A's secret\n")
        File(s.workspace(a.id), "a.txt").writeText("a")

        assertTrue(s.messages(b.id).isEmpty())
        assertEquals("", s.memory(b.id).read())
        assertFalse(File(s.workspace(b.id), "a.txt").exists())
        assertEquals("- A's secret\n", s.memory(a.id).read())
        assertTrue(s.workspace(a.id).canonicalPath != s.workspace(b.id).canonicalPath)
    }

    @Test fun `delete removes everything and rename keeps the old title for blanks`() {
        val s = store()
        val t = s.create("m", "u", "Old")
        s.setTitle(t.id, "  New name ")
        assertEquals("New name", s.meta(t.id)!!.title)
        s.setTitle(t.id, "   ")
        assertEquals("New name", s.meta(t.id)!!.title)
        s.delete(t.id)
        assertNull(s.meta(t.id))
        assertTrue(s.list().isEmpty())
    }

    @Test fun `append to an unknown thread is ignored and corrupt folders are skipped`() {
        val s = store()
        s.append("does-not-exist", Message.user("x"))
        File(tmp.root, "threads/broken").mkdirs()
        File(tmp.root, "threads/broken/thread.json").writeText("{not json")
        assertTrue(s.list().isEmpty())
    }

    @Test fun `thread ids cannot escape the store`() {
        val s = store()
        for (bad in listOf("../x", "a/b", "", "..", "a b")) {
            try { s.meta(bad); fail("accepted '$bad'") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun `persisted messages rebuild the same chat`() {
        val s = store()
        val t = s.create("m", "u")
        val call = ToolCall(FunctionCall("list_dir", kotlinx.serialization.json.JsonObject(emptyMap())))
        listOf(Message.user("ls"), Message.assistant("", listOf(call)), Message.tool("list_dir", "a.txt"), Message.assistant("One file."))
            .forEach { s.append(t.id, it) }
        var id = 0L
        val items = rebuildItems(s.messages(t.id)) { ++id }
        assertEquals(listOf("User", "ToolCall", "Assistant"), items.map { it::class.simpleName })
        assertEquals(ToolStatus.Done, (items[1] as ChatItem.ToolCall).status)
    }

    @Test fun `the workspace is saved, and threads saved before it existed are on the device`() {
        val s = store()
        val remote = s.create("m", "u", workspace = "remote:abc")
        assertEquals("remote:abc", s.meta(remote.id)!!.workspace)
        assertEquals("device", s.create("m", "u").workspace)
        val id = "legacy-thread"
        File(tmp.root, "threads/$id").mkdirs()
        File(tmp.root, "threads/$id/thread.json").writeText("""{"id":"$id","title":"Old","model":"m","baseUrl":"u","createdAt":1,"updatedAt":2}""")
        assertEquals("device", s.meta(id)!!.workspace)
    }

    @Test fun `renaming keeps a thread where it is in the list and does not count as activity`() {
        val s = store()
        val a = s.create("m", "u", "A")
        val b = s.create("m", "u", "B")
        val before = s.meta(a.id)!!.updatedAt
        s.setTitle(a.id, "Renamed")
        assertEquals(before, s.meta(a.id)!!.updatedAt)
        assertEquals(listOf("B", "Renamed"), s.list().map { it.title })
        assertEquals(b.id, s.list().first().id)
    }

    @Test fun `a renamed thread keeps its name after the store is reopened`() {
        val s = store()
        val t = s.create("m", "u", "Old")
        s.setTitle(t.id, "New name")
        assertEquals("New name", FileThreadStore(File(tmp.root, "threads")).meta(t.id)!!.title)
    }

    @Test fun `run state, unread and the last error are saved without reordering the list`() {
        val s = store()
        val a = s.create("m", "u", "A")
        val b = s.create("m", "u", "B")
        val before = s.meta(a.id)!!.updatedAt
        s.setRun(a.id, RunState.Failed, error = "Request failed", unread = true)
        val m = FileThreadStore(File(tmp.root, "threads")).meta(a.id)!! // reopened, so it was really written
        assertEquals(RunState.Failed, m.runState)
        assertEquals("Request failed", m.lastError)
        assertTrue(m.unread)
        assertEquals(before, m.updatedAt)
        assertEquals(listOf(b.id, a.id), s.list().map { it.id })
    }

    @Test fun `seeing a thread clears the markers but not a live run`() {
        val s = store()
        val a = s.create("m", "u", "A")
        s.setRun(a.id, RunState.Stopped, unread = true)
        s.markSeen(a.id)
        assertEquals(RunState.Idle, s.meta(a.id)!!.runState)
        assertFalse(s.meta(a.id)!!.unread)
        s.setRun(a.id, RunState.Running)
        s.markSeen(a.id)
        assertEquals(RunState.Running, s.meta(a.id)!!.runState)
    }

    @Test fun `a thread still marked running after a restart becomes interrupted`() {
        val s = store()
        val a = s.create("m", "u", "A")
        val b = s.create("m", "u", "B")
        s.setRun(a.id, RunState.Running)
        s.setRun(b.id, RunState.Failed, error = "x")
        s.interruptRunning()
        assertEquals(RunState.Interrupted, s.meta(a.id)!!.runState)
        assertEquals(RunState.Failed, s.meta(b.id)!!.runState)
    }

    @Test fun `threads saved before run state existed are idle and read`() {
        val s = store()
        val id = "old-thread"
        File(tmp.root, "threads/$id").mkdirs()
        File(tmp.root, "threads/$id/thread.json").writeText("""{"id":"$id","title":"Old","model":"m","baseUrl":"u","createdAt":1,"updatedAt":2}""")
        assertEquals(RunState.Idle, s.meta(id)!!.runState)
        assertFalse(s.meta(id)!!.unread)
    }
}
