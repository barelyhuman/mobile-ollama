package com.barelyhuman.kamal.assistant

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class ToolStatus { Running, Done, Error }

/** What the chat screen shows. Built live from agent events and rebuilt from a saved transcript. */
sealed interface ChatItem {
    val id: Long
    data class User(override val id: Long, val text: String) : ChatItem
    data class Assistant(
        override val id: Long,
        val text: String,
        val reasoning: String = "",
        val thinking: Boolean = false,
        val thoughtMs: Long? = null,
    ) : ChatItem
    data class ToolCall(
        override val id: Long,
        val name: String,
        val summary: String,
        val status: ToolStatus,
        val output: String? = null,
    ) : ChatItem
}

fun summarizeArgs(args: JsonElement): String {
    val obj = args as? JsonObject ?: return args.toString().take(60)
    return obj.entries.joinToString(", ") { (k, v) ->
        val text = (v as? JsonPrimitive)?.content ?: v.toString()
        "$k=${text.replace("\n", "⏎").take(48)}"
    }
}

fun toolStatusFor(output: String) = if (output.startsWith("error")) ToolStatus.Error else ToolStatus.Done

/**
 * Rebuilds the chat from a saved transcript. Harness nudges are hidden; tool calls with no result show as interrupted,
 * unless [unfinishedAreRunning]: a run that is still going has a call in progress, not an interrupted one.
 */
fun rebuildItems(messages: List<Message>, unfinishedAreRunning: Boolean = false, nextId: () -> Long): List<ChatItem> {
    val items = mutableListOf<ChatItem>()
    val waiting = ArrayDeque<Int>()
    for (m in messages) {
        when (m.role) {
            "user" -> if (m.content != EMPTY_REPLY_NUDGE && m.content != CONTINUE_PROMPT) items += ChatItem.User(nextId(), m.content)
            "assistant" -> {
                if (m.content.isNotBlank() || !m.reasoning.isNullOrBlank()) {
                    items += ChatItem.Assistant(nextId(), m.content, m.reasoning.orEmpty(), thinking = false, thoughtMs = m.thoughtMs)
                }
                for (call in m.toolCalls.orEmpty()) {
                    items += ChatItem.ToolCall(nextId(), call.function.name, summarizeArgs(call.function.arguments), ToolStatus.Running)
                    waiting += items.lastIndex
                }
            }
            "tool" -> {
                val at = waiting.firstOrNull { (items[it] as ChatItem.ToolCall).name == m.toolName } ?: waiting.firstOrNull()
                if (at != null) {
                    waiting.remove(at)
                    items[at] = (items[at] as ChatItem.ToolCall).copy(status = toolStatusFor(m.content), output = m.content)
                }
            }
        }
    }
    if (!unfinishedAreRunning) for (at in waiting) items[at] = (items[at] as ChatItem.ToolCall).copy(status = ToolStatus.Error, output = "interrupted before it finished")
    return items
}

fun titleFrom(text: String): String {
    val line = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    return if (line.length <= 40) line.ifEmpty { "New thread" } else line.take(39).trimEnd() + "…"
}

/** What the chat list draws: messages as they are, and each unbroken run of tool calls folded into one group. */
sealed interface ChatRow {
    val id: Long
    data class Message(val item: ChatItem) : ChatRow { override val id get() = item.id }
    data class ToolGroup(val calls: List<ChatItem.ToolCall>) : ChatRow {
        override val id get() = calls.first().id
        val running get() = calls.count { it.status == ToolStatus.Running }
        val failed get() = calls.count { it.status == ToolStatus.Error }
    }
}

fun groupItems(items: List<ChatItem>): List<ChatRow> {
    val rows = mutableListOf<ChatRow>()
    val run = mutableListOf<ChatItem.ToolCall>()
    fun flush() { if (run.isNotEmpty()) { rows += ChatRow.ToolGroup(run.toList()); run.clear() } }
    for (item in items) {
        if (item is ChatItem.ToolCall) run += item else { flush(); rows += ChatRow.Message(item) }
    }
    flush()
    return rows
}
