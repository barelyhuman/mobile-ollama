package com.barelyhuman.mobileollama.agent

import kotlinx.serialization.json.JsonObject

data class ModelReply(
    val message: Message,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
)

/** One model turn. Implemented by the real Ollama client and by scripted fakes in tests and evals. */
interface ModelClient {
    suspend fun chat(
        messages: List<Message>,
        tools: List<JsonObject>,
        onText: (String) -> Unit = {},
    ): ModelReply
}
