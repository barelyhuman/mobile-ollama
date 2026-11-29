package com.barelyhuman.mobileollama.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendTest {
    @Test fun `cloud needs a key`() {
        val cloud = Backend("https://ollama.com")
        assertTrue(cloud.needsApiKey)
        assertEquals("Ollama Cloud needs an API key", cloud.validate(""))
        assertNull(cloud.validate("k"))
    }

    @Test fun `keys are never sent over plain http`() {
        assertEquals("API keys are only sent over https://", Backend("http://ollama.com").validate("k"))
        assertEquals("API keys are only sent over https://", Backend("http://192.168.1.5:11434").validate("k"))
    }

    @Test fun `self-hosted servers do not need a key and may use http`() {
        val lan = Backend("http://192.168.1.5:11434")
        assertFalse(lan.needsApiKey)
        assertNull(lan.validate(null))
        assertNull(lan.validate(""))
    }

    @Test fun `only the real ollama host counts as cloud`() {
        assertTrue(Backend("https://ollama.com/").needsApiKey)
        assertTrue(Backend("https://api.ollama.com").needsApiKey)
        assertFalse(Backend("https://ollama.com.evil.example").needsApiKey)
        assertFalse(Backend("https://notollama.com").needsApiKey)
    }

    @Test fun `keys are stored per server`() {
        assertEquals("api-key:https://ollama.com", Backend("https://ollama.com").secretName)
        assertTrue(Backend("https://a").secretName != Backend("https://b").secretName)
    }
}
