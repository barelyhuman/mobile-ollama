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

class EngineException @JvmOverloads constructor(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Receives raw UTF-8 from the C++ side. Strings cross as bytes because JNI's own string conversion mangles emoji. */
fun interface BytesCallback { fun onBytes(bytes: ByteArray): Boolean }

/** The real implementation, backed by libkamal_engine.so. Call [init] once, with the app's native library folder, before loading. */
object JniApi : NativeApi {
    init { System.loadLibrary("kamal_engine") }

    @Volatile private var ready = false

    /** [nativeLibDir] is where the per-CPU ggml backend libraries are installed (ApplicationInfo.nativeLibraryDir). */
    @Synchronized fun init(nativeLibDir: String) {
        if (ready) return
        nativeInit(nativeLibDir.toByteArray(Charsets.UTF_8))
        ready = true
    }

    private external fun nativeInit(dir: ByteArray)
    private external fun nativeLoad(path: ByteArray, contextTokens: Int, threads: Int): Long
    private external fun nativeChat(handle: Long, messages: ByteArray, tools: ByteArray, temperature: Float, maxTokens: Int, think: Boolean, callback: BytesCallback): ByteArray
    private external fun nativeInterrupt(handle: Long)
    private external fun nativeFree(handle: Long)

    override fun load(path: String, contextTokens: Int, threads: Int): Long {
        check(ready) { "JniApi.init must be called first" }
        return nativeLoad(path.toByteArray(Charsets.UTF_8), contextTokens, threads)
    }

    override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String =
        String(
            nativeChat(handle, messagesJson.toByteArray(Charsets.UTF_8), toolsJson.toByteArray(Charsets.UTF_8), temperature, maxTokens, think) { bytes ->
                onPiece.onPiece(String(bytes, Charsets.UTF_8))
            },
            Charsets.UTF_8,
        )

    override fun interrupt(handle: Long) = nativeInterrupt(handle)
    override fun free(handle: Long) = nativeFree(handle)
}
