package com.barelyhuman.kamal.assistant

import kotlinx.serialization.json.JsonObject

data class ModelReply(
    val message: Message,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    /** How long reading the prompt and writing the reply took, when the model reports it. */
    val promptMs: Long? = null,
    val genMs: Long? = null,
)

/** One model turn. Implemented by the real Ollama client and by scripted fakes in tests and evals. */
interface ModelClient {
    suspend fun chat(
        messages: List<Message>,
        tools: List<JsonObject>,
        onText: (String) -> Unit = {},
    ): ModelReply
}
