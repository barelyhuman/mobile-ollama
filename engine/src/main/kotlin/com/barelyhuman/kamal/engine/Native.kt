package com.barelyhuman.kamal.engine

/**
 * The few calls the C++ side offers. Everything crossing it is plain strings and numbers: messages and tools go in
 * as OpenAI-style JSON, and the reply comes back as one JSON object. Kept as an interface so the Kotlin side can be
 * tested on the JVM with a fake.
 */
interface NativeApi {
    /** Loads the model and returns a handle. Throws [EngineException] if it cannot. */
    fun load(path: String, contextTokens: Int, threads: Int): Long

    /**
     * Applies the model's chat template to [messagesJson] (and [toolsJson], `[]` for none), generates, and calls
     * [onPiece] with each piece of visible text as it is produced; returning false from it stops generation.
     * Returns the result as JSON, see [ChatResult].
     */
    fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String

    /** Asks a running [chat] on another thread to stop as soon as it can. */
    fun interrupt(handle: Long)

    fun free(handle: Long)
}

fun interface PieceCallback { fun onPiece(text: String): Boolean }

class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The real implementation, backed by libkamal_engine.so. */
object JniApi : NativeApi {
    init { System.loadLibrary("kamal_engine") }

    external fun nativeLoad(path: String, contextTokens: Int, threads: Int): Long
    external fun nativeChat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String
    external fun nativeInterrupt(handle: Long)
    external fun nativeFree(handle: Long)

    override fun load(path: String, contextTokens: Int, threads: Int) = nativeLoad(path, contextTokens, threads)
    override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback) =
        nativeChat(handle, messagesJson, toolsJson, temperature, maxTokens, think, onPiece)
    override fun interrupt(handle: Long) = nativeInterrupt(handle)
    override fun free(handle: Long) = nativeFree(handle)
}
