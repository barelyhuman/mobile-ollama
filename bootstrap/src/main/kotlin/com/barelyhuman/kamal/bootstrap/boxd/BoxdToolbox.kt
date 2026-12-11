package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.agent.Args
import com.barelyhuman.kamal.agent.Param
import com.barelyhuman.kamal.agent.ParamType
import com.barelyhuman.kamal.agent.Tool
import com.barelyhuman.kamal.agent.ToolException
import com.barelyhuman.kamal.agent.ToolResult
import java.io.IOException
import java.util.Base64
import java.util.UUID

private const val MAX_FILE_BYTES = 1_000_000L
private const val READ_PAGE_CHARS = 7_500
private const val OUTPUT_CHARS = 7_500
/** One exec carries its command as a single argument to bash, which Linux limits to 128 KiB. */
private const val CHUNK_CHARS = 60_000
private const val MAX_COMMAND_B64 = 90_000
private const val RAW_HEAD_TAIL_BYTES = 20_000
private const val EMPTY_WORKSPACE_HINT =
    ". The workspace folder is empty: a new boxd machine starts with none of your project files. Fetch them first with " +
        "run_command (for example `git clone <repo url> .`; git and gh are installed), or create files with write_file."
private const val END_TRAP = "trap \"printf '\\n@@END\\n'\" EXIT\n"

/**
 * The agent's tools for a thread on a boxd machine: files and a shell, all run through [BoxdApi.exec], working in
 * `<workspaceRoot>/<threadId>`. Names, parameters, readOnly flags and result formats match the phone sandbox
 * (`fileTools`) and the runner's `run_command`, so the model and the approval policy behave the same.
 *
 * Every call is one or more stateless `bash -c` scripts. Untrusted text (paths, contents, commands) always travels
 * base64-encoded and is decoded on the machine, never interpolated into the script.
 */
class BoxdToolbox(
    private val api: BoxdApi,
    private val machineId: String,
    private val workspaceRoot: String,
    private val threadId: String,
) {
    private val readPaths = mutableSetOf<String>()
    private val dir: String = workspaceRoot.trimEnd('/').let { if (it.isEmpty()) "" else it } + "/" + threadId

    suspend fun tools(): List<Tool> {
        require(threadId.isNotBlank() && '/' !in threadId && threadId != ".." && threadId != ".") { "invalid thread id" }
        return listOf(ReadFileTool(), ListDirTool(), GrepTool(), WriteFileTool(), EditFileTool(), RunCommandTool())
    }

    // ---- plumbing ----

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun unb64(s: String): ByteArray = try {
        Base64.getDecoder().decode(s.trim())
    } catch (e: IllegalArgumentException) {
        throw ToolException("error: unexpected reply from the machine (corrupt data)")
    }
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private class Reply(val fields: Map<String, String>, val data: String) {
        val res: String get() = fields["RES"] ?: ""
    }

    /** Every script ends with an END line (a trap in [prelude]/[END_TRAP]), so a cut-off or garbled reply is detected. */
    private suspend fun exec(script: String): Reply {
        val result = try {
            // boxd runs the exec command with /bin/sh, which is dash on Ubuntu: no $'..' quoting and other bash features these
            // scripts rely on. So hand the whole script to bash as one argument instead of trusting the exec shell.
            api.exec(machineId, "exec bash -c " + q(END_TRAP + script))
        } catch (e: BoxdException) {
            throw ToolException(mapBoxd(e))
        } catch (e: IOException) {
            throw ToolException("error: could not reach boxd (${e.message ?: e.javaClass.simpleName}). Check the network and retry in a moment.")
        }
        val out = result.output
        val endAt = out.lastIndexOf("\n@@END")
        if (endAt < 0) throw ToolException("error: unexpected reply from the machine (exit code ${result.exitCode}): ${out.trim().take(300)}")
        val body = out.substring(0, endAt + 1) // keeps the newline that ends the last line
        val dataMark = if (body.startsWith("@@DATA\n")) 0 else body.indexOf("\n@@DATA\n").let { if (it < 0) -1 else it + 1 }
        val head = if (dataMark < 0) body else body.substring(0, dataMark)
        val data = if (dataMark < 0) "" else body.substring(dataMark + "@@DATA\n".length).removeSuffix("\n")
        val fields = mutableMapOf<String, String>()
        for (line in head.lineSequence()) {
            if (!line.startsWith("@@")) continue
            val sp = line.indexOf(' ')
            val key = if (sp < 0) line.substring(2) else line.substring(2, sp)
            fields.putIfAbsent(key, if (sp < 0) "" else line.substring(sp + 1))
        }
        if ("RES" !in fields) {
            throw ToolException("error: unexpected reply from the machine (exit code ${result.exitCode}): ${out.trim().take(300)}")
        }
        return Reply(fields, data)
    }

    private fun mapBoxd(e: BoxdException): String = when (e.code) {
        BoxdStatus.UNAUTHENTICATED ->
            "error: boxd rejected the API key (unauthenticated). Open the app's boxd settings, enter a valid API key, and try again."
        BoxdStatus.PERMISSION_DENIED ->
            "error: boxd denied access to this machine (${e.message}). Check that the API key belongs to the machine's owner or organization."
        BoxdStatus.NOT_FOUND ->
            "error: the boxd machine no longer exists (it was deleted or expired). Create a new boxd workspace; files on the old machine are gone."
        BoxdStatus.UNAVAILABLE ->
            "error: boxd or the machine is unavailable right now (it may be waking up or the network dropped). Wait a few seconds and retry."
        else -> "error: boxd request failed: ${e.message}"
    }

    /**
     * Script prefix: creates the thread folder, resolves [path] (symlinks included) and refuses anything outside it.
     * Paths containing a newline or CR are refused outright, and the resolved path is read with a sentinel so command
     * substitution cannot strip trailing newlines (a name like "..\n" must not become ROOT/..).
     */
    private fun prelude(path: String?): String = buildString {
        appendLine("ROOT=${q(dir)}")
        appendLine("mkdir -p -- \"\$ROOT\" || { echo '@@RES nodir'; exit 0; }")
        appendLine("ROOT=\$(cd \"\$ROOT\" && pwd -P) || { echo '@@RES nodir'; exit 0; }")
        // A fresh boxd machine has no project files; say so, so a "does not exist" can tell the model how to get them.
        appendLine("[ -z \"\$(ls -A -- \"\$ROOT\" 2>/dev/null)\" ] && echo '@@EMPTYWS 1'")
        if (path != null) {
            appendLine("P=\$(printf %s ${q(b64(path))} | base64 -d; echo x); P=\${P%x}")
            appendLine("case \"\$P\" in *\$'\\n'*|*\$'\\r'*) echo '@@RES badpath'; exit 0;; esac")
            appendLine("case \"\$P\" in /*) T=\$P;; *) T=\$ROOT/\$P;; esac")
            appendLine("T=\$(realpath -m -- \"\$T\"; echo x); T=\${T%x}; T=\${T%\$'\\n'}")
            appendLine("case \"\$T\" in \"\$ROOT\"|\"\$ROOT\"/*) ;; *) echo '@@RES outside'; exit 0;; esac")
            appendLine("echo \"@@PATH \$(printf %s \"\$T\" | base64 -w0)\"")
        }
    }

    /** "does not exist", with a pointer when the whole workspace is empty (a new boxd machine has none of your files). */
    private fun Reply.missing(path: String): ToolException = ToolException(
        "error: $path does not exist" + if (fields["EMPTYWS"] == "1") EMPTY_WORKSPACE_HINT else "",
    )

    private fun checkPath(path: String): String {
        if (path.isBlank()) throw ToolException("error: path is empty")
        if ('\u0000' in path) throw ToolException("error: path contains a NUL character")
        return path
    }

    private fun Reply.resolved(path: String): String {
        when (res) {
            "outside" -> throw ToolException("error: '$path' is outside the workspace")
            "badpath" -> throw ToolException("error: path contains a newline or carriage return, which is not allowed")
            "nodir" -> throw ToolException("error: could not create the workspace folder on the machine")
        }
        return String(unb64(fields["PATH"] ?: throw ToolException("error: unexpected reply from the machine")), Charsets.UTF_8)
    }

    private suspend fun readRaw(path: String, maxBytes: Long = MAX_FILE_BYTES): Pair<String, ByteArray> {
        val r = exec(
            prelude(path) + """
            if [ -d "${'$'}T" ]; then echo '@@RES dir'; exit 0; fi
            if [ ! -e "${'$'}T" ]; then echo '@@RES missing'; exit 0; fi
            if [ ! -f "${'$'}T" ]; then echo '@@RES notfile'; exit 0; fi
            S=${'$'}(stat -c %s -- "${'$'}T") || { echo '@@RES unreadable'; exit 0; }
            if [ "${'$'}S" -gt $maxBytes ]; then echo '@@RES big'; exit 0; fi
            F=${'$'}(mktemp) || { echo '@@RES unreadable'; exit 0; }
            head -c ${maxBytes + 1} < "${'$'}T" > "${'$'}F" || { rm -f "${'$'}F"; echo '@@RES unreadable'; exit 0; }
            echo '@@RES ok'
            echo '@@DATA'
            base64 -w0 < "${'$'}F"
            rm -f "${'$'}F"
            """.trimIndent() + "\n",
        )
        val t = r.resolved(path)
        when (r.res) {
            "dir" -> throw ToolException("error: $path is a directory, use list_dir")
            "missing" -> throw r.missing(path)
            "notfile" -> throw ToolException("error: $path is not a regular file")
            "big" -> throw ToolException("error: file is larger than 1 MB; use grep to find the part you need")
            "unreadable" -> throw ToolException("error: $path could not be read (permission denied?)")
        }
        val bytes = unb64(r.data)
        if (bytes.size > maxBytes) throw ToolException("error: file is larger than 1 MB; use grep to find the part you need")
        return t to bytes
    }

    private fun rel(root: String, t: String) = if (t == root) "." else t.removePrefix("$root/")

    private fun splitLines(text: String): List<String> {
        val parts = text.split(Regex("\r\n|\n|\r"))
        return if (parts.isNotEmpty() && parts.last().isEmpty()) parts.dropLast(1) else parts
    }

    /**
     * Writes atomically: content goes to a temp file in the target's folder, then `mv` replaces the target. Large
     * content is staged in parts in a private (umask 077) temp file; each part has its own file so a repeated part
     * overwrites instead of duplicating.
     */
    private suspend fun writeBytes(path: String, bytes: ByteArray) {
        val enc = Base64.getEncoder().encodeToString(bytes)
        val chunks = enc.chunked(CHUNK_CHARS).ifEmpty { listOf("") }
        val finish = """
            D=${'$'}(dirname -- "${'$'}T")
            mkdir -p -- "${'$'}D" 2>/dev/null || { echo '@@RES mkdirfail'; exit 0; }
            if [ -d "${'$'}T" ]; then echo '@@RES isdir'; exit 0; fi
            TMP=${'$'}(mktemp -p "${'$'}D" .kamal-write-XXXXXX 2>/dev/null) || { echo '@@RES writefail'; exit 0; }
            MODE=${'$'}(stat -c %a -- "${'$'}T" 2>/dev/null || printf '%o' ${'$'}((0666 & ~${'$'}(umask))))
        """.trimIndent() + "\n"
        val commit = """
            chmod "${'$'}MODE" "${'$'}TMP" && mv -f -- "${'$'}TMP" "${'$'}T" || { rm -f -- "${'$'}TMP"; echo '@@RES writefail'; exit 0; }
            echo '@@RES ok'
        """.trimIndent() + "\n"
        var stage: String? = null
        val reply: Reply
        try {
            if (chunks.size <= 1) {
                reply = exec(prelude(path) + finish + "printf %s ${q(chunks[0])} | base64 -d > \"\$TMP\" || { rm -f -- \"\$TMP\"; echo '@@RES writefail'; exit 0; }\n" + commit)
            } else {
                val s = exec("S=\$(umask 077; mktemp /tmp/kamal-write-XXXXXX) || { echo '@@RES writefail'; exit 0; }\necho \"@@STAGE \$S\"\necho '@@RES ok'\n")
                val name = s.fields["STAGE"]?.takeIf { it.startsWith("/tmp/kamal-write-") && it.none { c -> c == '\n' || c == '\'' } }
                    ?: throw ToolException("error: could not stage the file on the machine (disk full?)")
                stage = name
                for ((i, c) in chunks.dropLast(1).withIndex()) {
                    val r = exec("(umask 077; printf %s ${q(c)} > ${q("$name.part.%05d".format(i))}) && echo '@@RES ok' || echo '@@RES writefail'\n")
                    if (r.res != "ok") throw ToolException("error: could not stage the file on the machine (disk full?)")
                }
                val lastPart = q("$name.part.%05d".format(chunks.size - 1))
                reply = exec(
                    prelude(path) + finish +
                        "(umask 077; printf %s ${q(chunks.last())} > $lastPart)\n" +
                        "cat ${q(name)}.part.* | base64 -d > \"\$TMP\" || { rm -f -- \"\$TMP\"; echo '@@RES writefail'; exit 0; }\n" + commit,
                )
            }
        } finally {
            stage?.let { st ->
                // Best effort, and it must still run when the tool call was cancelled.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { api.exec(machineId, "rm -f -- ${q(st)} ${q(st)}.part.*") }
                }
            }
        }
        reply.resolved(path)
        when (reply.res) {
            "isdir" -> throw ToolException("error: $path is a directory")
            "mkdirfail" -> throw ToolException("error: could not create the folder for $path (a parent is a file, or permission denied)")
            "writefail" -> throw ToolException("error: could not write $path (permission denied or disk full)")
        }
    }

    private data class Stat(val t: String, val kind: String, val size: Long, val emptyWorkspace: Boolean)

    private suspend fun stat(path: String): Stat {
        val r = exec(
            prelude(path) + """
            if [ -d "${'$'}T" ]; then echo '@@KIND dir'; elif [ -e "${'$'}T" ]; then echo '@@KIND file'; else echo '@@KIND none'; fi
            echo "@@SIZE ${'$'}(stat -c %s -- "${'$'}T" 2>/dev/null || echo 0)"
            echo '@@RES ok'
            """.trimIndent() + "\n",
        )
        val t = r.resolved(path)
        return Stat(t, r.fields["KIND"] ?: "none", r.fields["SIZE"]?.toLongOrNull() ?: 0, r.fields["EMPTYWS"] == "1")
    }

    // ---- tools ----

    private inner class ReadFileTool : Tool {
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
            val path = checkPath(args.string("path"))
            val (t, bytes) = readRaw(path)
            if (bytes.take(4096).any { it == 0.toByte() }) throw ToolException("error: $path looks like a binary file")
            val offset = (args.intOrNull("offset") ?: 1).coerceAtLeast(1)
            val limit = (args.intOrNull("limit") ?: 400).coerceIn(1, 2000)
            val lines = splitLines(String(bytes, Charsets.UTF_8))
            readPaths += t
            if (lines.isEmpty()) return ToolResult("(empty file)")
            if (offset > lines.size) throw ToolException("error: offset $offset is past the end of the file (${lines.size} lines)")
            val shown = mutableListOf<String>()
            var size = 0
            for ((i, l) in lines.drop(offset - 1).take(limit).withIndex()) {
                var row = "${(offset + i).toString().padStart(6)}\t$l"
                if (shown.isEmpty() && row.length > READ_PAGE_CHARS) {
                    row = row.take(READ_PAGE_CHARS) + " [line cut at $READ_PAGE_CHARS characters; use grep to find text in it]"
                } else if (size + row.length + 1 > READ_PAGE_CHARS) break
                shown += row
                size += row.length + 1
            }
            val last = offset + shown.size - 1
            val more = if (last < lines.size) "\n[showing lines $offset-$last of ${lines.size}; use offset=${last + 1} to continue]" else ""
            return ToolResult(shown.joinToString("\n") + more)
        }
    }

    private inner class ListDirTool : Tool {
        override val name = "list_dir"
        override val description = "List the entries of a directory. Directories end with '/'."
        override val readOnly = true
        override val params = listOf(Param("path", ParamType.STRING, "Directory path (use . for the workspace root)", required = false))

        override suspend fun execute(args: Args): ToolResult {
            val raw = args.stringOrNull("path")?.takeIf { it.isNotBlank() } ?: "."
            checkPath(raw)
            val r = exec(
                prelude(raw) + """
                if [ ! -e "${'$'}T" ]; then echo '@@RES missing'; exit 0; fi
                if [ ! -d "${'$'}T" ]; then echo '@@RES file'; exit 0; fi
                L=${'$'}(mktemp) || { echo '@@RES unlistable'; exit 0; }
                find -L "${'$'}T" -mindepth 1 -maxdepth 1 -printf '%y\t%f\0' > "${'$'}L" 2>/dev/null || { rm -f "${'$'}L"; echo '@@RES unlistable'; exit 0; }
                echo '@@RES ok'
                echo '@@DATA'
                base64 -w0 < "${'$'}L"
                rm -f "${'$'}L"
                """.trimIndent() + "\n",
            )
            r.resolved(raw)
            when (r.res) {
                "missing" -> throw r.missing(raw)
                "file" -> throw ToolException("error: $raw is a file, use read_file")
                "unlistable" -> throw ToolException("error: $raw could not be listed (permission denied?)")
            }
            val entries = String(unb64(r.data), Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                (it.substring(0, tab) == "d") to it.substring(tab + 1)
            }.sortedWith(compareBy({ !it.first }, { it.second })).map { if (it.first) it.second + "/" else it.second }
            if (entries.isEmpty()) return ToolResult("(empty directory)")
            val shown = entries.take(200)
            return ToolResult(shown.joinToString("\n") + if (entries.size > shown.size) "\n[${entries.size - shown.size} more entries not shown]" else "")
        }
    }

    private inner class GrepTool : Tool {
        override val name = "grep"
        override val description = "Search file contents with a regular expression. Returns path:line: text."
        override val readOnly = true
        override val params = listOf(
            Param("pattern", ParamType.STRING, "Regular expression to search for"),
            Param("path", ParamType.STRING, "Directory or file to search (default: workspace root)", required = false),
            Param("glob", ParamType.STRING, "Only search file names matching this glob, e.g. *.kt", required = false),
        )

        override suspend fun execute(args: Args): ToolResult {
            val pattern = args.string("pattern")
            if (pattern.isEmpty()) throw ToolException("error: pattern is empty")
            val raw = args.stringOrNull("path")?.takeIf { it.isNotBlank() } ?: "."
            checkPath(raw)
            val glob = args.stringOrNull("glob")?.takeIf { it.isNotBlank() }?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
            return runGrep(pattern, raw, glob)
        }

        private suspend fun runGrep(pattern: String, raw: String, glob: String?): ToolResult {
            val include = if (glob != null) "--include=\"\$G\"" else ""
            val r = exec(
                prelude(raw) + """
                if [ ! -e "${'$'}T" ]; then echo '@@RES missing'; exit 0; fi
                PAT=${'$'}(printf %s ${q(b64(pattern))} | base64 -d)
                G=${'$'}(printf %s ${q(b64(glob ?: ""))} | base64 -d)
                OUT=${'$'}(mktemp)
                if [ -d "${'$'}T" ]; then cd "${'$'}T" && ARG=.; else ARG=${'$'}T; fi
                grep -rIHnZ -P --exclude-dir='.?*' $include -e "${'$'}PAT" -- "${'$'}ARG" > "${'$'}OUT" 2>/dev/null; rc=${'$'}?
                NOTE=
                if [ "${'$'}rc" -ge 2 ] && [ ! -s "${'$'}OUT" ]; then
                  NOTE=1
                  grep -rIHnZ -F --exclude-dir='.?*' $include -e "${'$'}PAT" -- "${'$'}ARG" > "${'$'}OUT" 2>/dev/null
                fi
                echo '@@RES ok'
                echo "@@NOTE ${'$'}NOTE"
                echo '@@DATA'
                head -n 101 "${'$'}OUT" | base64 -w0
                rm -f "${'$'}OUT"
                """.trimIndent() + "\n",
            )
            val t = r.resolved(raw)
            if (r.res == "missing") throw r.missing(raw)
            val root = rootOf(t, raw)
            val text = String(unb64(r.data), Charsets.UTF_8)
            val hits = mutableListOf<String>()
            var truncated = false
            for (line in text.split('\n')) {
                if (line.isEmpty()) continue
                val nul = line.indexOf('\u0000')
                if (nul < 0) continue
                val file = line.substring(0, nul).let { if (it.startsWith("./")) t.trimEnd('/') + "/" + it.substring(2) else it }
                val rest = line.substring(nul + 1)
                val colon = rest.indexOf(':')
                if (colon < 0) continue
                if (hits.size >= 100) { truncated = true; break }
                hits += "${rel(root, file)}:${rest.substring(0, colon)}: ${rest.substring(colon + 1).trim().take(200)}"
            }
            val note = if (r.fields["NOTE"]?.isNotBlank() == true) "[invalid regex; searched for the literal text instead]\n" else ""
            if (hits.isEmpty()) return ToolResult(note + "no matches")
            return ToolResult(note + hits.joinToString("\n") + if (truncated) "\n[stopped at 100 matches; narrow the pattern or path]" else "")
        }

        /** Paths are shown relative to the workspace root, which is the resolved thread folder. */
        private suspend fun rootOf(t: String, raw: String): String = workspaceDir()
    }

    private var cachedRoot: String? = null
    private suspend fun workspaceDir(): String = cachedRoot ?: run {
        val r = exec(prelude(null) + "echo \"@@PATH \$(printf %s \"\$ROOT\" | base64 -w0)\"\necho '@@RES ok'\n")
        r.resolved("."). also { cachedRoot = it }
    }

    private inner class WriteFileTool : Tool {
        override val name = "write_file"
        override val description = "Create a file or fully replace one. An existing file must be read with read_file first."
        override val readOnly = false
        override val params = listOf(
            Param("path", ParamType.STRING, "File path relative to the workspace"),
            Param("content", ParamType.STRING, "Complete new file content"),
        )

        override suspend fun execute(args: Args): ToolResult {
            val path = checkPath(args.string("path"))
            val content = args.string("content")
            val (t, kind, _) = stat(path)
            if (kind == "dir") throw ToolException("error: $path is a directory")
            if (kind == "file" && t !in readPaths) {
                throw ToolException("error: $path already exists. Read it with read_file first, or use edit_file for a small change")
            }
            val bytes = content.toByteArray(Charsets.UTF_8)
            writeBytes(path, bytes)
            readPaths += t
            return ToolResult("wrote ${bytes.size} bytes to ${rel(workspaceDir(), t)}")
        }
    }

    private inner class EditFileTool : Tool {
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
            val path = checkPath(args.string("path"))
            val st = stat(path)
            val (t0, kind) = st
            if (kind != "file") throw ToolException("error: $path does not exist" + if (st.emptyWorkspace) EMPTY_WORKSPACE_HINT else "")
            if (t0 !in readPaths) throw ToolException("error: read $path with read_file before editing it")
            val givenOld = args.string("old_string")
            val givenNew = args.string("new_string")
            if (givenOld.isEmpty()) throw ToolException("error: old_string is empty. To create a file use write_file")
            if (givenOld == givenNew) throw ToolException("error: old_string and new_string are identical")
            val (t, bytes) = readRaw(path)
            val text = String(bytes, Charsets.UTF_8)
            val (old, new, note) = findEdit(text, givenOld, givenNew)
                ?: throw ToolException("error: old_string not found in $path. Re-read the file; whitespace must match exactly" + nearMisses(text, givenOld))
            val count = Regex(Regex.escape(old)).findAll(text).count()
            val all = args.boolean("replace_all")
            if (count > 1 && !all) {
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
            val updated = if (all) text.replace(old, new) else text.replaceFirst(old, new)
            writeBytes(path, updated.toByteArray(Charsets.UTF_8))
            val preview = (old.lines().map { "- ${it.removeSuffix("\r")}" } + new.lines().map { "+ ${it.removeSuffix("\r")}" }).take(20).joinToString("\n")
            return ToolResult("edited ${rel(workspaceDir(), t)} ($count replacement${if (count == 1) "" else "s"})${note?.let { " [$it]" }.orEmpty()}\n$preview")
        }
    }

    private inner class RunCommandTool : Tool {
        override val name = "run_command"
        override val description =
            "Run a shell command with bash in the workspace and get its output and exit code. Use it to run tests, builds, git and scripts. " +
                "Each call is a fresh shell (cd and variables do not persist) and there is no keyboard input."
        override val readOnly = false
        override val params = listOf(
            Param("command", ParamType.STRING, "The bash command line"),
            Param("timeout_seconds", ParamType.INTEGER, "Kill the command after this many seconds (default 120, max 600)", required = false),
        )

        override suspend fun execute(args: Args): ToolResult {
            val command = args.string("command")
            if (command.isBlank()) throw ToolException("error: command is empty")
            val timeoutSeconds = (args.intOrNull("timeout_seconds") ?: 120).coerceIn(1, 600)
            val enc = b64(command)
            if (enc.length > MAX_COMMAND_B64) {
                throw ToolException("error: command is too long (over ~65 KB). Write it to a script file with write_file and run that instead")
            }
            val h = RAW_HEAD_TAIL_BYTES
            val r = exec(
                prelude(null) + """
                cd "${'$'}ROOT" || { echo '@@RES nodir'; exit 0; }
                CMD=${'$'}(printf %s ${q(enc)} | base64 -d)
                OUT=${'$'}(mktemp) || { echo '@@RES notmp'; exit 0; }
                BASEPATH=${'$'}{PATH:-/usr/local/bin:/usr/bin:/bin}:/usr/local/go/bin
                T0=${'$'}(date +%s)
                timeout -k 5 $timeoutSeconds env -i PATH="${'$'}BASEPATH" HOME="${'$'}ROOT" LANG=C.UTF-8 TERM=dumb GIT_TERMINAL_PROMPT=0 PYTHONDONTWRITEBYTECODE=1 \
                  GIT_AUTHOR_NAME=Agent GIT_AUTHOR_EMAIL=agent@localhost GIT_COMMITTER_NAME=Agent GIT_COMMITTER_EMAIL=agent@localhost \
                  bash -c "${'$'}CMD" </dev/null >"${'$'}OUT" 2>&1
                rc=${'$'}?
                ELAPSED=${'$'}(( ${'$'}(date +%s) - T0 ))
                SZ=${'$'}(stat -c %s -- "${'$'}OUT")
                echo '@@RES ok'
                echo "@@RC ${'$'}rc"
                echo "@@ELAPSED ${'$'}ELAPSED"
                echo "@@SIZE ${'$'}SZ"
                echo '@@DATA'
                if [ "${'$'}SZ" -le ${2 * h} ]; then
                  base64 -w0 < "${'$'}OUT"; echo
                else
                  head -c $h "${'$'}OUT" | base64 -w0; echo
                  tail -c $h "${'$'}OUT" | base64 -w0; echo
                fi
                rm -f -- "${'$'}OUT"
                """.trimIndent() + "\n",
            )
            if (r.res == "notmp") throw ToolException("error: could not create a temporary file on the machine (disk full?)")
            if (r.res == "nodir") throw ToolException("error: could not create the workspace folder on the machine")
            val rc = r.fields["RC"]?.trim()?.toIntOrNull() ?: -1
            val size = r.fields["SIZE"]?.trim()?.toLongOrNull() ?: 0
            val parts = r.data.lines().filter { it.isNotBlank() }
            val decoded = parts.map { String(unb64(it), Charsets.UTF_8) }
            val raw = when {
                decoded.size >= 2 -> decoded[0] + "\n[... ${size - 2L * RAW_HEAD_TAIL_BYTES} bytes omitted ...]\n" + decoded[1]
                decoded.size == 1 -> decoded[0]
                else -> ""
            }
            val output = capChars(raw.trimEnd())
            val elapsed = r.fields["ELAPSED"]?.trim()?.toLongOrNull() ?: 0
            // 124/137 are also ordinary exit codes of the command itself: only a run that lasted the full limit timed out.
            val timedOut = (rc == 124 || rc == 137) && elapsed >= timeoutSeconds
            val footer = if (timedOut) "[timed out after $timeoutSeconds seconds; the command was killed]" else "[exit code $rc]"
            return ToolResult(if (output.isEmpty()) footer else "$output\n$footer", isError = timedOut)
        }

        private fun capChars(s: String): String {
            if (s.length <= OUTPUT_CHARS) return s
            val head = OUTPUT_CHARS / 2
            val tail = OUTPUT_CHARS - head
            return s.take(head) + "\n[... ${s.length - OUTPUT_CHARS} characters omitted ...]\n" + s.takeLast(tail)
        }
    }
}

// ---- edit matching, mirrored from the agent module's (internal) FileTools ----

private fun nearMisses(text: String, old: String): String {
    val want = old.lines().map { it.trim() }.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
    if (want.isEmpty()) return ""
    val lines = text.lines().map { it.removeSuffix("\r") }
    val hits = (0..lines.size - want.size).filter { start -> want.indices.all { lines[start + it].trim() == want[it] } }
    if (hits.isEmpty()) return ""
    val blocks = hits.take(3).joinToString("\n") { start -> "[line ${start + 1}]\n" + lines.subList(start, start + want.size).joinToString("\n") }
    return ". The same text with different whitespace or indentation is here; copy it exactly as shown:\n$blocks"
}

private data class EditMatch(val old: String, val new: String, val note: String?)

private val GUTTER = Regex("^ *\\d+\t")

private fun findEdit(text: String, old: String, new: String): EditMatch? {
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
