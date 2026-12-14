package com.barelyhuman.kamal.assistant

// Test fixture only: real file tools so the agent-loop tests exercise real tool behaviour. Not shipped in the app.

import java.io.File

private const val MAX_FILE_BYTES = 1_000_000L

private fun File.looksBinary(): Boolean = inputStream().use { s ->
    val buf = ByteArray(4096)
    val n = s.read(buf)
    (0 until maxOf(n, 0)).any { buf[it] == 0.toByte() }
}

fun fileTools(ws: Workspace): List<Tool> =
    listOf(ReadFile(ws), ListDir(ws), Grep(ws), WriteFile(ws), EditFile(ws))

class ReadFile(
    private val ws: Workspace,
    /** Kept below the agent loop's tool-output cap, so a page of long lines ends on a whole line with its "continue" footer. */
    private val maxChars: Int = 7_500,
) : Tool {
    override val name = "read_file"
    override val description = "Read a text file. Returns numbered lines (the numbers are not part of the file). " +
        "Long files come back a page at a time; the last line says which offset to continue from."
    override val readOnly = true
    override val params = listOf(
        Param("path", ParamType.STRING, "File path relative to the workspace"),
        Param("offset", ParamType.INTEGER, "First line to read, 1-based (default 1)", required = false),
        Param("limit", ParamType.INTEGER, "Max lines to return (default 400)", required = false),
    )

    override suspend fun execute(args: Args): ToolResult {
        val file = ws.resolve(args.string("path"))
        if (!file.exists()) throw ToolException("error: ${args.string("path")} does not exist")
        if (file.isDirectory) throw ToolException("error: ${args.string("path")} is a directory, use list_dir")
        if (file.length() > MAX_FILE_BYTES) throw ToolException("error: file is larger than 1 MB; use grep to find the part you need")
        if (file.looksBinary()) throw ToolException("error: ${args.string("path")} looks like a binary file")
        val offset = (args.intOrNull("offset") ?: 1).coerceAtLeast(1)
        val limit = (args.intOrNull("limit") ?: 400).coerceIn(1, 2000)
        val lines = file.readLines()
        ws.markRead(file)
        if (lines.isEmpty()) return ToolResult("(empty file)")
        if (offset > lines.size) throw ToolException("error: offset $offset is past the end of the file (${lines.size} lines)")
        val shown = mutableListOf<String>()
        var size = 0
        for ((i, l) in lines.drop(offset - 1).take(limit).withIndex()) {
            var row = "${(offset + i).toString().padStart(6)}\t$l"
            if (shown.isEmpty() && row.length > maxChars) {
                // One huge line (minified code, data): show its start rather than nothing.
                row = row.take(maxChars) + " [line cut at $maxChars characters; use grep to find text in it]"
            } else if (size + row.length + 1 > maxChars) break
            shown += row
            size += row.length + 1
        }
        val body = shown.joinToString("\n")
        val last = offset + shown.size - 1
        val more = if (last < lines.size) "\n[showing lines $offset-$last of ${lines.size}; use offset=${last + 1} to continue]" else ""
        return ToolResult(body + more)
    }
}

class ListDir(private val ws: Workspace) : Tool {
    override val name = "list_dir"
    override val description = "List the entries of a directory. Directories end with '/'."
    override val readOnly = true
    override val params = listOf(Param("path", ParamType.STRING, "Directory path (use . for the workspace root)", required = false))

    override suspend fun execute(args: Args): ToolResult {
        val raw = args.stringOrNull("path") ?: "."
        val dir = ws.resolve(raw)
        if (!dir.exists()) throw ToolException("error: $raw does not exist")
        if (!dir.isDirectory) throw ToolException("error: $raw is a file, use read_file")
        val entries = dir.listFiles().orEmpty()
            .sortedWith(compareBy({ !it.isDirectory }, { it.name }))
            .map { if (it.isDirectory) it.name + "/" else it.name }
        if (entries.isEmpty()) return ToolResult("(empty directory)")
        val shown = entries.take(200)
        return ToolResult(shown.joinToString("\n") + if (entries.size > shown.size) "\n[${entries.size - shown.size} more entries not shown]" else "")
    }
}

class Grep(private val ws: Workspace) : Tool {
    override val name = "grep"
    override val description = "Search file contents with a regular expression. Returns path:line: text."
    override val readOnly = true
    override val params = listOf(
        Param("pattern", ParamType.STRING, "Regular expression to search for"),
        Param("path", ParamType.STRING, "Directory or file to search (default: workspace root)", required = false),
        Param("glob", ParamType.STRING, "Only search file names matching this glob, e.g. *.kt", required = false),
    )

    override suspend fun execute(args: Args): ToolResult {
        // Models often search for code as typed ("total(", "a[0]"); an invalid regex is searched as literal text.
        var note = ""
        val regex = runCatching { Regex(args.string("pattern")) }.getOrElse {
            note = "[invalid regex (${it.message?.lineSequence()?.first()?.trim()}); searched for the literal text instead]\n"
            Regex(Regex.escape(args.string("pattern")))
        }
        val start = ws.resolve(args.stringOrNull("path") ?: ".")
        if (!start.exists()) throw ToolException("error: ${args.stringOrNull("path")} does not exist")
        val glob = args.stringOrNull("glob")?.takeIf { it.isNotBlank() }?.let { Glob(it) }
        val hits = mutableListOf<String>()
        var truncated = false
        var searched = 0
        val files = if (start.isFile) sequenceOf(start) else start.walkTopDown()
            .onEnter { !it.name.startsWith(".") || it == start }
            .filter { it.isFile }
        for (f in files) {
            if (glob != null && !glob.matches(ws.relative(f), f.name)) continue
            if (f.length() > MAX_FILE_BYTES || f.looksBinary()) continue
            searched++
            f.useLines { lines ->
                lines.forEachIndexed { i, line ->
                    if (hits.size >= 100) { truncated = true; return@forEachIndexed }
                    if (regex.containsMatchIn(line)) hits += "${ws.relative(f)}:${i + 1}: ${line.trim().take(200)}"
                }
            }
            if (truncated) break
        }
        if (searched == 0) return ToolResult("no matches: no files were searched. Check the path and glob (try without a glob)")
        if (hits.isEmpty()) return ToolResult(note + "no matches (searched $searched file${if (searched == 1) "" else "s"})")
        return ToolResult(note + hits.joinToString("\n") + if (truncated) "\n[stopped at 100 matches; narrow the pattern or path]" else "")
    }
}

/** `*.kt` matches a file name at any depth; a glob containing `/` (like `src/**/*.kt`) matches the relative path. */
internal class Glob(glob: String) {
    private val onPath = glob.contains('/')
    private val regex: Regex = Regex(buildString {
        var i = 0
        while (i < glob.length) {
            when {
                glob.startsWith("**/", i) -> { append("(?:.*/)?"); i += 3 }
                glob.startsWith("**", i) -> { append(".*"); i += 2 }
                glob[i] == '*' -> { append("[^/]*"); i++ }
                glob[i] == '?' -> { append("[^/]"); i++ }
                else -> { append(Regex.escape(glob[i].toString())); i++ }
            }
        }
    })

    fun matches(relativePath: String, name: String): Boolean = regex.matches(if (onPath) relativePath else name)
}

class WriteFile(private val ws: Workspace) : Tool {
    override val name = "write_file"
    override val description = "Create a file or fully replace one. An existing file must be read with read_file first."
    override val readOnly = false
    override val params = listOf(
        Param("path", ParamType.STRING, "File path relative to the workspace"),
        Param("content", ParamType.STRING, "Complete new file content"),
    )

    override suspend fun execute(args: Args): ToolResult {
        val file = ws.resolve(args.string("path"))
        if (file.isDirectory) throw ToolException("error: ${args.string("path")} is a directory")
        if (file.exists() && !ws.wasRead(file)) {
            throw ToolException("error: ${args.string("path")} already exists. Read it with read_file first, or use edit_file for a small change")
        }
        file.parentFile?.mkdirs()
        val content = args.string("content")
        file.writeText(content)
        ws.markRead(file)
        return ToolResult("wrote ${content.toByteArray().size} bytes to ${ws.relative(file)}")
    }
}

class EditFile(private val ws: Workspace) : Tool {
    override val name = "edit_file"
    override val description = "Replace exact text in a file. old_string must match exactly once unless replace_all is true. Read the file first."
    override val readOnly = false
    override val params = listOf(
        Param("path", ParamType.STRING, "File path relative to the workspace"),
        Param("old_string", ParamType.STRING, "Exact text to replace, including whitespace"),
        Param("new_string", ParamType.STRING, "Replacement text"),
        Param("replace_all", ParamType.BOOLEAN, "Replace every occurrence (default false)", required = false),
    )

    override suspend fun execute(args: Args): ToolResult {
        val file = ws.resolve(args.string("path"))
        if (!file.isFile) throw ToolException("error: ${args.string("path")} does not exist")
        if (!ws.wasRead(file)) throw ToolException("error: read ${args.string("path")} with read_file before editing it")
        val givenOld = args.string("old_string")
        val givenNew = args.string("new_string")
        if (givenOld.isEmpty()) throw ToolException("error: old_string is empty. To create a file use write_file")
        if (givenOld == givenNew) throw ToolException("error: old_string and new_string are identical")
        val text = file.readText()
        val (old, new, note) = findEdit(text, givenOld, givenNew)
            ?: throw ToolException("error: old_string not found in ${args.string("path")}. Re-read the file; whitespace must match exactly" + nearMisses(text, givenOld))
        val count = Regex(Regex.escape(old)).findAll(text).count()
        if (count > 1 && !args.boolean("replace_all")) {
            val lines = text.lines()
            val extra = old.count { it == '\n' }
            val candidates = Regex(Regex.escape(old)).findAll(text).take(5).joinToString("\n") { m ->
                val line = text.substring(0, m.range.first).count { it == '\n' }
                "[line ${line + 1}]\n" + (maxOf(0, line - 2)..minOf(lines.lastIndex, line + extra)).joinToString("\n") { lines[it] }
            }
            throw ToolException(
                "error: old_string appears $count times, so it is ambiguous. Do NOT set replace_all unless you want all $count changed. " +
                    "Instead copy the block for the one you want below as old_string, then change only what you need:\n$candidates",
            )
        }
        file.writeText(if (args.boolean("replace_all")) text.replace(old, new) else text.replaceFirst(old, new))
        val preview = (old.lines().map { "- ${it.removeSuffix("\r")}" } + new.lines().map { "+ ${it.removeSuffix("\r")}" }).take(20).joinToString("\n")
        return ToolResult("edited ${ws.relative(file)} ($count replacement${if (count == 1) "" else "s"})${note?.let { " [$it]" }.orEmpty()}\n$preview")
    }
}

/**
 * For a failed edit: where the file has lines that equal old_string's lines once surrounding whitespace is ignored
 * (wrong indentation, tabs vs spaces, trailing spaces), shown verbatim so the model can copy them. Empty if none.
 */
internal fun nearMisses(text: String, old: String): String {
    val want = old.lines().map { it.trim() }.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
    if (want.isEmpty()) return ""
    val lines = text.lines().map { it.removeSuffix("\r") }
    val hits = (0..lines.size - want.size).filter { start -> want.indices.all { lines[start + it].trim() == want[it] } }
    if (hits.isEmpty()) return ""
    val blocks = hits.take(3).joinToString("\n") { start -> "[line ${start + 1}]\n" + lines.subList(start, start + want.size).joinToString("\n") }
    return ". The same text with different whitespace or indentation is here; copy it exactly as shown:\n$blocks"
}

internal data class EditMatch(val old: String, val new: String, val note: String?)

private val GUTTER = Regex("^ *\\d+\t")

/**
 * The exact old_string if it occurs, else the first repair that does:
 * - CRLF files: read_file shows lines without their `\r`, so a multi-line old_string copied from it has bare `\n`.
 * - read_file's line-number gutter (`     5<TAB>`) pasted into old_string (and new_string). Only stripped when every
 *   non-empty line carries it, so real text that starts with digits and a tab is left alone.
 * Repairs are reported so the model learns the right form.
 */
internal fun findEdit(text: String, old: String, new: String): EditMatch? {
    fun occurs(s: String) = s.isNotEmpty() && text.contains(s)
    if (occurs(old)) return EditMatch(old, new, null)
    val crlf = text.contains("\r\n")
    fun toCrlf(s: String) = s.replace("\r\n", "\n").replace("\n", "\r\n")
    if (crlf && '\n' in old) {
        val o = toCrlf(old)
        if (occurs(o)) return EditMatch(o, toCrlf(new), "matched with the file's CRLF line endings")
    }
    fun hasGutter(s: String) = s.lines().filter { it.isNotBlank() }.let { ls -> ls.isNotEmpty() && ls.all { GUTTER.containsMatchIn(it) } }
    fun strip(s: String) = s.lines().joinToString("\n") { it.replaceFirst(GUTTER, "") }
    if (hasGutter(old)) {
        var o = strip(old)
        var n = if (hasGutter(new)) strip(new) else new
        if (crlf && !occurs(o) && '\n' in o) { o = toCrlf(o); n = toCrlf(n) }
        if (occurs(o) && o != n) return EditMatch(o, n, "removed read_file line numbers from old_string; do not include them")
    }
    return null
}
