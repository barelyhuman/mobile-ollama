package com.barelyhuman.kamal.assistant

import kotlinx.serialization.json.JsonObject

/** Why the model stopped writing. [LENGTH] means it hit [GenOptions.maxTokens] (or the context) and was cut off. */
enum class StopReason { EOS, STOP, LENGTH, ABORT }

/** Per-call generation options. Changing them never requires reloading the model. */
data class GenOptions(
    /** Let a thinking model reason before answering (ignored by models without a thinking mode). */
    val think: Boolean = false,
    /** Hard cap on tokens written in this call. */
    val maxTokens: Int = 1024,
)

data class ModelReply(
    val message: Message,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    /** How long reading the prompt and writing the reply took, when the model reports it. */
    val promptMs: Long? = null,
    val genMs: Long? = null,
    /** Why generation ended, when the model reports it. */
    val stop: StopReason? = null,
    /** The model's reasoning ("thinking") for this reply, separate from [Message.content]. Never sent back to the model. */
    val reasoning: String = "",
    /** Prompt tokens that were already in the model's cache and did not have to be read again. */
    val cachedTokens: Int? = null,
)

/**
 * One model turn. Implemented by the on-device engine and by scripted fakes in tests.
 * The trailing lambda of a call binds to [onText]; [onReasoning] receives reasoning text as it streams.
 */
interface ModelClient {
    suspend fun chat(
        messages: List<Message>,
        tools: List<JsonObject>,
        options: GenOptions = GenOptions(),
        onReasoning: (String) -> Unit = {},
        onText: (String) -> Unit = {},
    ): ModelReply

    /** Exact prompt size in tokens for these messages and tools, or null if the model cannot tell (callers then estimate). */
    suspend fun countTokens(messages: List<Message>, tools: List<JsonObject>): Int? = null
}
