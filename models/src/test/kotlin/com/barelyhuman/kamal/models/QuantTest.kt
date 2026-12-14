package com.barelyhuman.kamal.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantTest {
    @Test fun `labels are read from file names`() {
        assertEquals("Q4_K_M", quantLabel("granite-4.0-h-micro-Q4_K_M.gguf"))
        assertEquals("IQ3_XXS", quantLabel("Qwen3-4B-IQ3_XXS.gguf"))
        assertEquals("Q4_K_XL", quantLabel("Qwen3-4B-UD-Q4_K_XL.gguf"))
        assertEquals("BF16", quantLabel("model-bf16.gguf"))
        assertEquals("TQ1_0", quantLabel("bitnet-TQ1_0.gguf"))
        assertEquals("MXFP4", quantLabel("gpt-oss-20b-MXFP4.gguf"))
        assertEquals("Q8_0", quantLabel("repo__sub/Qwen3-1.7B-Q8_0.gguf"))
        assertNull(quantLabel("Qwen3-4B.gguf"))
    }

    @Test fun `Q4_K_M is the usual pick`() {
        val q = quantInfo("Q4_K_M")!!
        assertEquals("4", q.bits)
        assertEquals(Verdict.Recommended, q.verdict)
        assertEquals("4-bit, medium · the usual pick: close to full quality", q.short)
    }

    @Test fun `i-quants and sizes are spelled out`() {
        assertEquals("3-bit, i-quant, extra-extra small · worse answers; only if 4-bit does not fit", quantInfo("IQ3_XXS")!!.short)
        assertEquals(Verdict.Recommended, quantInfo("IQ4_XS")!!.verdict)
        assertTrue(quantInfo("Q8_0")!!.short.startsWith("8-bit · "))
        assertTrue(quantInfo("q5_k_s")!!.short.startsWith("5-bit, small · "))
    }

    @Test fun `too small or too big is marked to avoid`() {
        assertEquals(Verdict.Avoid, quantInfo("Q2_K")!!.verdict)
        assertEquals(Verdict.Avoid, quantInfo("IQ1_S")!!.verdict)
        assertEquals(Verdict.Avoid, quantInfo("BF16")!!.verdict)
        assertEquals(Verdict.Avoid, quantInfo("F32")!!.verdict)
        assertEquals(Verdict.Avoid, quantInfo("TQ2_0")!!.verdict)
        assertEquals(Verdict.Ok, quantInfo("Q6_K")!!.verdict)
    }

    @Test fun `unknown labels say nothing rather than guess`() {
        assertNull(quantInfo(null))
        assertNull(quantInfo("GGUF"))
    }

    @Test fun `the glossary covers every part of a name`() {
        val keys = QUANT_GLOSSARY.joinToString(" ") { it.first }
        for (part in listOf("Q4", "K", "S, M, L", "IQ", "XS", "Q8_0", "F16", "Which one?")) assertTrue(part, keys.contains(part))
    }
}
