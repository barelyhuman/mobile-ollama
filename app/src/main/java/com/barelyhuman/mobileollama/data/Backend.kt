package com.barelyhuman.mobileollama.data

/** A server the app talks to. Only the URL is configured; Ollama Cloud is the one that requires a key. */
data class Backend(val baseUrl: String) {
    val needsApiKey: Boolean get() = CLOUD_HOST.containsMatchIn(baseUrl)

    /** Keys are stored per server URL, so switching servers never sends one server's key to another. */
    val secretName: String get() = "api-key:$baseUrl"

    fun validate(apiKey: String?): String? = when {
        !apiKey.isNullOrBlank() && !baseUrl.startsWith("https://") -> "API keys are only sent over https://"
        needsApiKey && apiKey.isNullOrBlank() -> "Ollama Cloud needs an API key"
        else -> null
    }

    private companion object {
        val CLOUD_HOST = Regex("^https?://([^/:@]+\\.)?ollama\\.com([:/]|$)")
    }
}
