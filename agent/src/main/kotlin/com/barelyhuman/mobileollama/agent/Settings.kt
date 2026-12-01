package com.barelyhuman.mobileollama.agent

import kotlinx.serialization.Serializable

/** User-configurable options. The API key is a secret and is stored separately. */
@Serializable
data class AppSettings(
    val baseUrl: String = "https://ollama.com",
    val defaultModel: String = "",
    val numCtx: Int = 16_384,
    val temperature: Double = 0.2,
    /** Skip the approval sheet for writes and commands (like Claude Code's accept-everything mode). */
    val alwaysAllow: Boolean = false,
) {
    fun coerced() = copy(
        baseUrl = baseUrl.trim().trimEnd('/'),
        defaultModel = defaultModel.trim(),
        numCtx = numCtx.coerceIn(2_048, 131_072),
        temperature = temperature.coerceIn(0.0, 2.0),
    )

    fun validationError(): String? = when {
        !(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) -> "Server URL must start with http:// or https://"
        baseUrl.substringAfter("://").isBlank() -> "Server URL is missing a host"
        else -> null
    }

    fun modelOptions() = ModelOptions(numCtx = numCtx, temperature = temperature)

    /** Characters of conversation to send. About 4 characters per token, keeping a quarter of the window for the reply and tool specs. */
    fun contextCharBudget() = numCtx * 3
}
