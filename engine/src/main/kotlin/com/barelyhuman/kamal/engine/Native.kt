package com.barelyhuman.kamal.engine

/**
 * The few calls the C++ side offers. Everything crossing it is plain strings and numbers: messages and tools go in
 * as OpenAI-style JSON, and the reply comes back as one JSON object. Kept as an interface so the Kotlin side can be
 * tested on the JVM with a fake.
 */
interface NativeApi {
    /** Loads the model and returns a handle. [gpu] puts the layers on the GPU when there is one. Throws [EngineException] if it cannot. */
    fun load(path: String, contextTokens: Int, threads: Int, gpu: Boolean = false): Long

    /** What the backends said while loading: which devices were found and how many layers went to the GPU. */
    fun backendLog(): String = ""

    /** How many of the model's layers the load actually put on the GPU; 0 when it ran on the CPU. */
    fun gpuLayers(handle: Long): Int = 0

    /** True when the model has recurrent (Mamba/SSM) layers, which are kept on the CPU even when [load] is asked for the GPU. */
    fun recurrent(handle: Long): Boolean = false

    /**
     * Applies the model's chat template to [messagesJson] (and [toolsJson], `[]` for none), generates, and calls
     * [onPiece] with each piece of text as it is produced (on [CHANNEL_CONTENT] or [CHANNEL_REASONING]); returning
     * false from it stops generation. Returns the result as JSON: content, reasoning, tool_calls, prompt_tokens,
     * cached_tokens, completion_tokens, prompt_ms, gen_ms, stop (eos/stop/length/abort), or {"error": ...}.
     * All calls on one handle must come from the same thread (ggml pins the calling thread as a compute worker).
     */
    fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String

    /** Size in tokens of the prompt [chat] would build for these messages and tools; -1 when it cannot be built. */
    fun countTokens(handle: Long, messagesJson: String, toolsJson: String, think: Boolean): Int = -1

    /** Asks a running [chat] on another thread to stop as soon as it can. */
    fun interrupt(handle: Long)

    /** Forgets an [interrupt] that no chat consumed. [chat] does not reset it by itself, so the caller does between chats. */
    fun clearInterrupt(handle: Long) {}

    fun free(handle: Long)
}

const val CHANNEL_CONTENT = 0
const val CHANNEL_REASONING = 1

fun interface PieceCallback { fun onPiece(channel: Int, text: String): Boolean }

class EngineException @JvmOverloads constructor(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Receives raw UTF-8 from the C++ side. Strings cross as bytes because JNI's own string conversion mangles emoji. */
fun interface BytesCallback { fun onBytes(channel: Int, bytes: ByteArray): Boolean }

/** The real implementation, backed by libkamal_engine.so. Call [init] once, with the app's native library folder, before loading. */
object JniApi : NativeApi {
    init { System.loadLibrary("kamal_engine") }

    @Volatile private var ready = false

    /**
     * [nativeLibDir] is where the per-CPU and GPU backend libraries are installed (ApplicationInfo.nativeLibraryDir).
     * [kernelCacheDir] is a folder the app may write, where the GPU driver keeps its compiled kernels so they are not
     * rebuilt (it takes seconds) every time a model loads.
     */
    @Synchronized fun init(nativeLibDir: String, kernelCacheDir: String) {
        if (ready) return
        nativeInit(nativeLibDir.toByteArray(Charsets.UTF_8), kernelCacheDir.toByteArray(Charsets.UTF_8))
        ready = true
    }

    private external fun nativeInit(dir: ByteArray, cacheDir: ByteArray)
    private external fun nativeBackendLog(): ByteArray
    private external fun nativeLoad(path: ByteArray, contextTokens: Int, threads: Int, gpu: Boolean): Long
    private external fun nativeGpuLayers(handle: Long): Int
    private external fun nativeRecurrent(handle: Long): Boolean
    private external fun nativeChat(handle: Long, messages: ByteArray, tools: ByteArray, temperature: Float, maxTokens: Int, think: Boolean, callback: BytesCallback): ByteArray
    private external fun nativeCountTokens(handle: Long, messages: ByteArray, tools: ByteArray, think: Boolean): Int
    private external fun nativeInterrupt(handle: Long)
    private external fun nativeClearInterrupt(handle: Long)
    private external fun nativeSetLogFile(path: ByteArray)
    private external fun nativeRecentLog(): ByteArray
    private external fun nativeFree(handle: Long)

    override fun load(path: String, contextTokens: Int, threads: Int, gpu: Boolean): Long {
        check(ready) { "JniApi.init must be called first" }
        return nativeLoad(path.toByteArray(Charsets.UTF_8), contextTokens, threads, gpu)
    }

    override fun backendLog(): String = String(nativeBackendLog(), Charsets.UTF_8)

    override fun gpuLayers(handle: Long): Int = nativeGpuLayers(handle)
    override fun recurrent(handle: Long): Boolean = nativeRecurrent(handle)

    override fun chat(handle: Long, messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String =
        String(
            nativeChat(handle, messagesJson.toByteArray(Charsets.UTF_8), toolsJson.toByteArray(Charsets.UTF_8), temperature, maxTokens, think) { channel, bytes ->
                onPiece.onPiece(channel, String(bytes, Charsets.UTF_8))
            },
            Charsets.UTF_8,
        )

    override fun countTokens(handle: Long, messagesJson: String, toolsJson: String, think: Boolean): Int =
        nativeCountTokens(handle, messagesJson.toByteArray(Charsets.UTF_8), toolsJson.toByteArray(Charsets.UTF_8), think)

    /**
     * Native warnings and errors are also appended to [path] (bounded, written with plain write() so they survive a
     * native crash), and a ggml abort writes its message there. Call after [init]; an empty path turns it off.
     */
    fun setLogFile(path: String) = nativeSetLogFile(path.toByteArray(Charsets.UTF_8))

    /** The last ~200 warning/error lines from the native libraries. */
    fun recentLog(): String = String(nativeRecentLog(), Charsets.UTF_8)

    override fun interrupt(handle: Long) = nativeInterrupt(handle)
    override fun clearInterrupt(handle: Long) = nativeClearInterrupt(handle)
    override fun free(handle: Long) = nativeFree(handle)
}
