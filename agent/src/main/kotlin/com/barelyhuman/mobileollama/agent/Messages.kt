package com.barelyhuman.mobileollama.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

val AgentJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class FunctionCall(val name: String, val arguments: JsonElement = JsonObject(emptyMap()))

@Serializable
data class ToolCall(val function: FunctionCall)

/** One entry of an Ollama /api/chat conversation, including tool calls and tool results. */
@Serializable
data class Message(
    val role: String,
    val content: String = "",
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerialName("tool_name") val toolName: String? = null,
) {
    companion object {
        fun system(text: String) = Message("system", text)
        fun user(text: String) = Message("user", text)
        fun assistant(text: String, toolCalls: List<ToolCall>? = null) = Message("assistant", text, toolCalls)
        fun tool(name: String, content: String) = Message("tool", content, toolName = name)
    }
}
