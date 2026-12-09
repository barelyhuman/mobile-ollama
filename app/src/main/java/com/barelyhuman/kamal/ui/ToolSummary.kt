package com.barelyhuman.kamal.ui

import com.barelyhuman.kamal.agent.ChatItem
import com.barelyhuman.kamal.agent.ToolStatus

/** Wording for tool calls (DESIGN.md 6.7). Pure so it can be unit-tested without Compose. */

private val argKey = Regex("""(?:^|, )([A-Za-z_][A-Za-z0-9_]*)=""")

/** Parses the `k=v, k=v` text of [ChatItem.ToolCall.summary]. Values may contain ", ", so keys are found first. */
internal fun parseSummaryArgs(summary: String): Map<String, String> {
    val hits = argKey.findAll(summary).toList()
    val out = LinkedHashMap<String, String>()
    hits.forEachIndexed { i, m ->
        val end = if (i + 1 < hits.size) hits[i + 1].range.first else summary.length
        out.putIfAbsent(m.groupValues[1], summary.substring(m.range.last + 1, end).replace("⏎", " ").trim())
    }
    return out
}

internal fun basename(path: String): String {
    val trimmed = path.trim().trimEnd('/')
    return if (trimmed.isEmpty()) path.trim() else trimmed.substringAfterLast('/')
}

private fun ChatItem.ToolCall.arg(vararg keys: String): String? =
    parseSummaryArgs(summary).let { args -> keys.firstNotNullOfOrNull { args[it]?.takeIf { v -> v.isNotEmpty() } } }

private fun phrase(verb: String, arg: String?) = if (arg.isNullOrEmpty()) verb else "$verb $arg"

/** One row's label: "Reading notes.md" while it runs, "Read notes.md" once it is done or failed. */
fun describeTool(call: ChatItem.ToolCall): String {
    val running = call.status == ToolStatus.Running
    return when (call.name) {
        "read_file" -> phrase(if (running) "Reading" else "Read", call.arg("path")?.let(::basename))
        "list_dir" -> phrase(if (running) "Listing" else "Listed", call.arg("path")?.let(::basename))
        "grep" -> phrase(if (running) "Searching" else "Searched", call.arg("pattern")?.let { "\"$it\"" })
        "edit_file" -> phrase(if (running) "Editing" else "Edited", call.arg("path")?.let(::basename))
        "write_file" -> phrase(if (running) "Writing" else "Wrote", call.arg("path")?.let(::basename))
        "run_command" -> phrase(if (running) "Running" else "Ran", call.arg("command"))
        "remember" -> if (running) "Saving note" else "Saved note"
        "forget" -> if (running) "Removing note" else "Removed note"
        "web_search" -> phrase(if (running) "Searching web for" else "Searched web for", call.arg("query")?.let { "\"$it\"" })
        "web_fetch" -> phrase(if (running) "Fetching" else "Fetched", call.arg("url")?.let { basename(it) })
        else -> call.name
    }
}

private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

/** "Read 2 files · edited 1 · 1 failed": parts in order of first appearance, first word capitalised. */
fun toolSummary(calls: List<ChatItem.ToolCall>): String {
    val counts = LinkedHashMap<String, Int>()
    for (c in calls) {
        val group = when (c.name) {
            "read_file", "list_dir", "grep", "run_command", "web_search", "web_fetch" -> c.name
            "edit_file", "write_file" -> "edit"
            "remember", "forget" -> "notes"
            else -> "other"
        }
        counts[group] = (counts[group] ?: 0) + 1
    }
    val parts = counts.map { (group, n) ->
        when (group) {
            "read_file" -> "read ${plural(n, "file", "files")}"
            "list_dir" -> "listed ${plural(n, "folder", "folders")}"
            "grep" -> "searched ${plural(n, "time", "times")}"
            "edit" -> "edited $n"
            "run_command" -> "ran ${plural(n, "command", "commands")}"
            "web_search" -> "web searched ${plural(n, "time", "times")}"
            "web_fetch" -> "fetched ${plural(n, "page", "pages")}"
            "notes" -> "updated notes"
            else -> plural(n, "tool call", "tool calls")
        }
    }
    val text = parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
    val failed = calls.count { it.status == ToolStatus.Error }
    return if (failed > 0) "$text · $failed failed" else text
}
