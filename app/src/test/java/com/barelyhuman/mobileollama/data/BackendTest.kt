package com.barelyhuman.mobileollama.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackendTest {
    @Test fun `cloud needs a key`() {
        assertEquals("Ollama Cloud needs an API key", Backend.OllamaCloud.validate(""))
        assertNull(Backend.OllamaCloud.validate("k"))
    }

    @Test fun `keys are never sent over plain http`() {
        val insecure = Backend.OllamaCloud.copy(baseUrl = "http://ollama.com")
        assertEquals("API keys are only sent over https://", insecure.validate("k"))
    }

    @Test fun `keyless backends may use http`() {
        assertNull(Backend("lan", "LAN", "http://192.168.1.5:11434", needsApiKey = false).validate(null))
    }
}
