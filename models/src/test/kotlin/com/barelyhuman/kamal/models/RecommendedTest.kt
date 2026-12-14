package com.barelyhuman.kamal.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendedTest {
    private fun names(ram: Long) = recommendedFor(ram).map { it.label }

    @Test fun `tier boundaries`() {
        assertEquals(listOf("Qwen3 1.7B", "Granite 4.0 H Micro", "Qwen3 4B Instruct 2507", "Granite 4.0 H Tiny"), names(10_000_000_000))
        assertEquals(listOf("Qwen3 1.7B", "Granite 4.0 H Micro", "Qwen3 4B Instruct 2507"), names(9_999_999_999))
        assertEquals(names(9_999_999_999), names(7_000_000_000))
        assertEquals(listOf("Qwen3 1.7B", "Granite 4.0 H Micro"), names(6_999_999_999))
        assertEquals(names(6_999_999_999), names(5_000_000_000))
        assertEquals(listOf("Qwen3 1.7B"), names(4_999_999_999))
        assertEquals(listOf("Qwen3 1.7B"), names(0))
    }

    @Test fun `entries carry a verified size and hash`() {
        for (r in recommendedFor(16_000_000_000)) {
            assertEquals(64, r.sha256!!.length)
            assertTrue(r.path.endsWith(".gguf"))
        }
    }

    @Test fun `no pick is too big on its own tier`() {
        for (ram in listOf(3_000_000_000L, 4_999_999_999, 5_000_000_000, 6_999_999_999, 7_000_000_000, 9_999_999_999, 10_000_000_000, 12_000_000_000)) {
            for (r in recommendedFor(ram)) assertNotEquals("${r.label} on $ram", Fit.TooBig, fitFor(r.sizeBytes, ram))
        }
    }
}
