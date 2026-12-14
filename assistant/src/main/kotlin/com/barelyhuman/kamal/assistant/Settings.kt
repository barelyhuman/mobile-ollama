package com.barelyhuman.kamal.assistant

import kotlinx.serialization.Serializable

/** User-configurable options. Everything runs on the phone, so there is no server address or key. */
@Serializable
data class AppSettings(
    /** File name of the default model in the local model store; empty until one is downloaded. */
    val defaultModel: String = "",
    /** Context window in tokens. Small on-device models are memory-bound, so the default is modest. */
    val numCtx: Int = 4_096,
    val temperature: Double = 0.7,
    /** CPU threads used for generation. 0 = automatic: one fewer than the fast cores (2-3), pinned to those cores. */
    val threads: Int = 0,
    /** Run the model on the GPU when the phone has a supported one. Turns itself off if it ever stops the app. */
    val useGpu: Boolean = true,
    /**
     * Set when the app turned [useGpu] off after it was stopped while the GPU was in use, so Settings can say why the
     * switch is off instead of leaving it looking like a choice. Cleared by the next save.
     */
    val gpuTurnedOff: Boolean = false,
    /**
     * Why this model's GPU run was not kept, when the app turned the GPU off because it measured it slower than the CPU
     * ("The GPU wrote at 3.8 tok/s on this model; the CPU managed 4.9"). Empty for the other reasons.
     */
    val gpuTurnedOffNote: String = "",
    /** Replaces the built-in persona when not blank. */
    val systemPrompt: String = "",
    /** Whether new threads let a thinking model reason first. A thread can override it (see ThreadMeta.think). */
    val thinkByDefault: Boolean = false,
) {
    fun coerced() = copy(
        defaultModel = defaultModel.trim(),
        numCtx = numCtx.coerceIn(1_024, 8_192),
        temperature = temperature.coerceIn(0.0, 2.0),
        threads = threads.coerceIn(0, 8),
    )

    fun validationError(): String? = null

    /** Characters of conversation to send. About 3 characters per token, keeping a quarter of the window for the reply. */
    fun contextCharBudget() = numCtx * 2
}
