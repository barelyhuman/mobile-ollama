package com.barelyhuman.kamal.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * What the phone sends to start an agent run that lives on the runner, so it goes on if the app is closed.
 *
 * [apiKey] is the person's Ollama key. It is sent per run over the pinned TLS connection, held in memory for the
 * length of the run, and never written to disk, logged, or included in any response.
 */
@Serializable
class StartRun(
    val baseUrl: String,
    val model: String,
    val apiKey: String? = null,
    val numCtx: Int,
    val temperature: Double,
    val contextCharBudget: Int,
    val alwaysAllow: Boolean = false,
    val notes: String = "",
    /** The whole transcript so far, ending with the new user message. The system prompt is added on the runner. */
    val history: List<Message>,
) {
    // Never print the key, even by accident in a log or a test failure.
    override fun toString() = "StartRun($model at $baseUrl, ${history.size} messages)"
}

@Serializable
enum class RunStatus { Running, WaitingApproval, Completed, Failed, Stopped }

@Serializable
data class ToolActivity(val name: String, val args: JsonObject = JsonObject(emptyMap()))

@Serializable
data class PendingAction(val toolName: String, val preview: String)

/**
 * Where a run is, as one self-contained picture rather than a stream of events. The phone asks for the messages from
 * the count it already has, so a lost response, a phone that was off for a day, or a restarted app all come back to
 * the same place without replaying anything.
 */
@Serializable
data class RunSnapshot(
    val status: RunStatus,
    /** Index in the thread's transcript of the first entry of [messages]. */
    val from: Int,
    val messages: List<Message>,
    /** Total messages in the run's transcript, so [from] + [messages].size == [total]. */
    val total: Int,
    /** The assistant's reply while it is still being written. */
    val partial: String = "",
    /** The tool call in progress, if any. */
    val tool: ToolActivity? = null,
    val pending: PendingAction? = null,
    /** The thread's notes as the run sees them (the agent can add and remove notes). */
    val notes: String? = null,
    /** How the run ended, once it has. */
    val finish: FinishReason? = null,
    val error: String? = null,
) {
    val finished: Boolean get() = status == RunStatus.Completed || status == RunStatus.Failed || status == RunStatus.Stopped
}

@Serializable
data class Approval(val allow: Boolean)

@Serializable
data class AlwaysAllow(val on: Boolean)

/** The text shown when asking to approve a tool call. Shared so the phone and the runner agree. */
fun describeToolCall(tool: String, args: Map<String, Any>): String = when (tool) {
    "edit_file" -> "${args["path"]}\n" + (args["old_string"] as String).lines().joinToString("\n") { "- $it" } +
        "\n" + (args["new_string"] as String).lines().joinToString("\n") { "+ $it" }
    "write_file" -> "${args["path"]}\n" + (args["content"] as String)
    "run_command" -> "$ ${args["command"]}" + (args["timeout_seconds"]?.let { "\n(stops after $it s)" } ?: "")
    "web_search" -> "query: ${args["query"]}"
    "web_fetch" -> args["url"].toString()
    else -> args.entries.joinToString("\n") { "${it.key}: ${it.value}" }
}.take(600)
