package com.barelyhuman.mobileollama.agent.thread

import com.barelyhuman.mobileollama.agent.AgentJson
import com.barelyhuman.mobileollama.agent.FileMemory
import com.barelyhuman.mobileollama.agent.Memory
import com.barelyhuman.mobileollama.agent.Message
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
)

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

    /** Changes the model future messages use. Like a rename, it is not activity: the thread keeps its place in the list. */
    @Synchronized fun setModel(id: String, model: String) {
        meta(id)?.let { if (model.isNotBlank()) writeMeta(it.copy(model = model.trim())) }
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
