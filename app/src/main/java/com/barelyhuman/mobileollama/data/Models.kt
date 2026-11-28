package com.barelyhuman.mobileollama.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ChatMessage(val role: String, val content: String)

@Serializable
data class ModelInfo(val name: String, val size: Long? = null)

@Serializable
internal data class TagsResponse(val models: List<ModelInfo> = emptyList())

@Serializable
internal data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val stream: Boolean = true,
)

@Serializable
data class ChatChunk(
    val model: String? = null,
    val message: ChatMessage? = null,
    val done: Boolean = false,
    @SerialName("done_reason") val doneReason: String? = null,
    val error: String? = null,
)

@Serializable
internal data class ErrorBody(val error: String? = null)
