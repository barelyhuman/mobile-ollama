package com.barelyhuman.kamal.assistant.thread

import com.barelyhuman.kamal.assistant.AgentJson
import com.barelyhuman.kamal.assistant.FileMemory
import com.barelyhuman.kamal.assistant.Memory
import com.barelyhuman.kamal.assistant.Message
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

@Serializable
data class ThreadMeta(
    val id: String,
    val title: String,
    val model: String,
    val baseUrl: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** "device" (the phone's sandbox) or "remote:<environment id>". Threads saved before this existed are on the device. */
    val workspace: String = DEVICE_WORKSPACE,
    /** How the last run ended, so the state survives leaving the chat and restarting the app. */
    val runState: RunState = RunState.Idle,
    /** A run finished while the person was elsewhere and they have not opened the thread since. */
    val unread: Boolean = false,
    /** Why the last run failed, when [runState] is [RunState.Failed]. */
    val lastError: String? = null,
)

/** [Running] is only ever true while this process is alive; after a restart it is reported as [Interrupted]. */
@Serializable
enum class RunState { Idle, Running, Stopped, Failed, Interrupted }

const val DEVICE_WORKSPACE = "device"
const val REMOTE_PREFIX = "remote:"

/**
 * Each thread is a folder: `thread.json` (metadata), `messages.jsonl` (transcript, one message per line,
 * appended as it happens), `memory.md` (the thread's notes) and `workspace/` (its files). Threads share nothing.
 */
class FileThreadStore(
    private val root: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    init { root.mkdirs() }

    private fun dir(id: String): File {
        require(ID.matches(id)) { "invalid thread id" }
        return File(root, id)
    }

    @Synchronized fun create(model: String, baseUrl: String, title: String = "New thread", workspace: String = DEVICE_WORKSPACE): ThreadMeta {
        val id = newId()
        val now = clock()
        val meta = ThreadMeta(id, title, model, baseUrl, now, now, workspace)
        workspace(id).mkdirs()
        writeMeta(meta)
        return meta
    }

    @Synchronized fun list(): List<ThreadMeta> =
        root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { readMeta(it) }.sortedByDescending { it.updatedAt }

    @Synchronized fun meta(id: String): ThreadMeta? = readMeta(dir(id))

    /** Tolerates a torn last line, which is what a process killed mid-append leaves behind. */
    @Synchronized fun messages(id: String): List<Message> {
        val file = File(dir(id), "messages.jsonl")
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { line ->
            if (line.isBlank()) null else runCatching { AgentJson.decodeFromString<Message>(line) }.getOrNull()
        }
    }

    @Synchronized fun append(id: String, message: Message) {
        val meta = meta(id) ?: return
        val file = File(dir(id), "messages.jsonl")
        // A crash can leave a half-written last line; start a new line so it does not swallow this message.
        val torn = file.isFile && file.length() > 0 && file.inputStream().use { it.skip(file.length() - 1); it.read() } != '\n'.code
        file.appendText((if (torn) "\n" else "") + AgentJson.encodeToString(message) + "\n")
        writeMeta(meta.copy(updatedAt = clock()))
    }

    @Synchronized fun setTitle(id: String, title: String) {
        meta(id)?.let { writeMeta(it.copy(title = title.trim().ifEmpty { it.title })) }
    }

    /** Records how a run is going. Deliberately keeps `updatedAt`, so the list order is not shuffled by status changes. */
    @Synchronized fun setRun(id: String, state: RunState, error: String? = null, unread: Boolean? = null) {
        val meta = meta(id) ?: return
        writeMeta(meta.copy(runState = state, lastError = error, unread = unread ?: meta.unread))
    }

    /** The person has looked at the thread: clears "new reply" and any finished-run marker. A live run stays Running. */
    @Synchronized fun markSeen(id: String) {
        val meta = meta(id) ?: return
        writeMeta(meta.copy(unread = false, lastError = null, runState = if (meta.runState == RunState.Running) meta.runState else RunState.Idle))
    }

    /** At startup nothing can really be running: a thread still marked Running lost its run when the process died. */
    @Synchronized fun interruptRunning(only: (ThreadMeta) -> Boolean = { true }) {
        for (meta in list().filter { it.runState == RunState.Running && only(it) }) writeMeta(meta.copy(runState = RunState.Interrupted))
    }

    /** Like [setRun] but for a run that is still going, noting why it is flagged without ending it. */
    @Synchronized fun setLastError(id: String, error: String?) {
        meta(id)?.let { writeMeta(it.copy(lastError = error)) }
    }

    @Synchronized fun delete(id: String) {
        dir(id).deleteRecursively()
    }

    fun workspace(id: String): File = File(dir(id), "workspace")
    fun memory(id: String): Memory = FileMemory(File(dir(id), "memory.md"))

    private fun readMeta(dir: File): ThreadMeta? =
        File(dir, "thread.json").takeIf { it.isFile }?.let { runCatching { AgentJson.decodeFromString<ThreadMeta>(it.readText()) }.getOrNull() }

    private fun writeMeta(meta: ThreadMeta) {
        val target = File(dir(meta.id), "thread.json")
        val tmp = File(target.parentFile, "thread.json.tmp")
        tmp.writeText(AgentJson.encodeToString(meta))
        if (!tmp.renameTo(target)) { target.writeText(tmp.readText()); tmp.delete() }
    }

    private companion object {
        val ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}
