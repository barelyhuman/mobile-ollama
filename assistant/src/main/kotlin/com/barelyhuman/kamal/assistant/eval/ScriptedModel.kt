package com.barelyhuman.kamal.assistant.eval

import com.barelyhuman.kamal.assistant.FunctionCall
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.ModelReply
import com.barelyhuman.kamal.assistant.ToolCall
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/** Replays fixed replies in order. Lets the harness be tested end to end with no model or network. */
class ScriptedModel(
    replies: List<ModelReply>,
    /** When set, [countTokens] answers with this; otherwise null (callers estimate). */
    private val counter: ((List<Message>, List<JsonObject>) -> Int)? = null,
) : ModelClient {
    constructor(replies: List<Message>) : this(replies.map { ModelReply(it) })

    private val queue = ArrayDeque(replies)
    val received = mutableListOf<List<Message>>()
    val optionsSeen = mutableListOf<GenOptions>()

    override suspend fun countTokens(messages: List<Message>, tools: List<JsonObject>): Int? = counter?.invoke(messages, tools)

    override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
        received += messages.toList()
        optionsSeen += options
        val scripted = queue.removeFirstOrNull() ?: throw IOException("scripted model has no more replies")
        val reply = scripted.message
        if (scripted.reasoning.isNotEmpty()) onReasoning(scripted.reasoning)
        if (reply.content.isNotEmpty()) onText(reply.content)
        return scripted.copy(
            promptTokens = scripted.promptTokens ?: (messages.sumOf { it.content.length } / 4),
            completionTokens = scripted.completionTokens ?: (reply.content.length / 4),
        )
    }
}

fun toolCall(name: String, vararg args: Pair<String, String>) = ToolCall(
    FunctionCall(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }),
)

fun callMessage(vararg calls: ToolCall) = Message.assistant("", calls.toList())
