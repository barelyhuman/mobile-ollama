package com.barelyhuman.mobileollama.data

/** Where an Ollama server lives and whether it needs a bearer token. */
data class Backend(
    val id: String,
    val name: String,
    val baseUrl: String,
    val needsApiKey: Boolean,
) {
    val requiresHttps: Boolean get() = needsApiKey

    fun validate(apiKey: String?): String? = when {
        requiresHttps && !baseUrl.startsWith("https://") -> "API keys are only sent over https://"
        needsApiKey && apiKey.isNullOrBlank() -> "$name needs an API key"
        else -> null
    }

    companion object {
        val OllamaCloud = Backend(
            id = "ollama-cloud",
            name = "Ollama Cloud",
            baseUrl = "https://ollama.com",
            needsApiKey = true,
        )
    }
}
