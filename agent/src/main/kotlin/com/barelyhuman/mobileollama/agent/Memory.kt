package com.barelyhuman.mobileollama.agent

import java.io.File

/** A thread's notes: short facts the agent saves and sees again on every step, even after old context is trimmed. */
interface Memory {
    fun read(): String
    fun write(text: String)
}

class FileMemory(private val file: File) : Memory {
    @Synchronized override fun read(): String = if (file.isFile) file.readText() else ""
    @Synchronized override fun write(text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }
}

class InMemoryMemory(private var text: String = "") : Memory {
    @Synchronized override fun read() = text
    @Synchronized override fun write(text: String) { this.text = text }
}

const val MEMORY_LIMIT_CHARS = 4_000

fun memoryTools(memory: Memory): List<Tool> = listOf(Remember(memory), Forget(memory))

class Remember(private val memory: Memory) : Tool {
    override val name = "remember"
    override val description =
        "Save one short, durable fact for this thread (a user preference, name or decision). Not for file contents or temporary details."
    // Writes only the thread's private notes, never user files, so it does not need approval.
    override val readOnly = true
    override val params = listOf(Param("note", ParamType.STRING, "One short fact, one line"))

    override suspend fun execute(args: Args): ToolResult {
        val note = args.string("note").lines().joinToString(" ") { it.trim() }.trim()
        if (note.isEmpty()) throw ToolException("error: note is empty")
        if (note.length > 300) throw ToolException("error: note is ${note.length} characters; keep it under 300")
        val lines = memory.read().lines().filter { it.isNotBlank() }
        if (lines.any { it.removePrefix("- ").equals(note, ignoreCase = true) }) return ToolResult("already saved")
        val updated = (lines + "- $note").joinToString("\n") + "\n"
        if (updated.length > MEMORY_LIMIT_CHARS) {
            throw ToolException("error: notes are full (${memory.read().length}/$MEMORY_LIMIT_CHARS characters). Use forget to remove outdated notes first")
        }
        memory.write(updated)
        return ToolResult("saved")
    }
}

class Forget(private val memory: Memory) : Tool {
    override val name = "forget"
    override val description = "Remove saved notes that contain the given text."
    override val readOnly = true
    override val params = listOf(Param("match", ParamType.STRING, "Text to look for in notes (at least 3 characters)"))

    override suspend fun execute(args: Args): ToolResult {
        val match = args.string("match").trim()
        if (match.length < 3) throw ToolException("error: match must be at least 3 characters")
        val lines = memory.read().lines().filter { it.isNotBlank() }
        val kept = lines.filterNot { it.contains(match, ignoreCase = true) }
        if (kept.size == lines.size) throw ToolException("error: no saved note contains '$match'")
        memory.write(if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n")
        return ToolResult("removed ${lines.size - kept.size} note${if (lines.size - kept.size == 1) "" else "s"}")
    }
}
