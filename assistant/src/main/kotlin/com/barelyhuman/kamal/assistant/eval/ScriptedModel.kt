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
class ScriptedModel(replies: List<Message>) : ModelClient {
    private val queue = ArrayDeque(replies)
    val received = mutableListOf<List<Message>>()

    override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
        received += messages.toList()
        val reply = queue.removeFirstOrNull() ?: throw IOException("scripted model has no more replies")
        if (reply.content.isNotEmpty()) onText(reply.content)
        return ModelReply(reply, promptTokens = messages.sumOf { it.content.length } / 4, completionTokens = reply.content.length / 4)
    }
}

fun toolCall(name: String, vararg args: Pair<String, String>) = ToolCall(
    FunctionCall(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }),
)

fun callMessage(vararg calls: ToolCall) = Message.assistant("", calls.toList())
