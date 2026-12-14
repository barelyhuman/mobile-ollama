package com.barelyhuman.kamal.engine

import com.barelyhuman.kamal.assistant.AgentJson
import com.barelyhuman.kamal.assistant.FunctionCall
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.ModelReply
import com.barelyhuman.kamal.assistant.StopReason
import com.barelyhuman.kamal.assistant.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext

/** Identifies one [LlamaEngine.chat] call, so that only that call can be interrupted through it. */
class ChatCall

/**
 * A model held in memory. Loading is slow, so one instance is made per chat model and closed when it is no longer needed.
 *
 * Every native call runs on one dedicated thread (ggml pins the calling thread as compute worker 0, and the thread
 * pool keeps its threads on the big cores). [chat] calls take turns, and [close] waits for the running one.
 */
class LlamaEngine(private val api: NativeApi, val modelPath: String, contextTokens: Int, threads: Int, val gpu: Boolean = false) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "kamal-native").apply { isDaemon = true } }
    private val handle: Long
    /** How many of the model's layers the load actually put on the GPU; 0 when it runs on the CPU. */
    val gpuLayers: Int
    /** True for hybrid models (Mamba/SSM layers): those stay on the CPU even when the GPU is on, because it is slower for them. */
    val recurrent: Boolean

    init {
        try {
            val (h, layers, rec) = executor.submit<Triple<Long, Int, Boolean>> {
                val loaded = api.load(modelPath, contextTokens, threads, gpu)
                Triple(loaded, api.gpuLayers(loaded), api.recurrent(loaded))
            }.get()
            handle = h
            gpuLayers = if (gpu) layers else 0
            recurrent = rec
        } catch (e: ExecutionException) {
            executor.shutdown()
            throw (e.cause ?: e)
        }
    }

    /** What the backends reported while this model loaded (devices found, layers on the GPU). */
    val backendLog: String get() = api.backendLog()

    private val monitor = Object()
    private val turn = ReentrantLock(true)
    private var closed = false          // guarded by monitor
    private var freed = false           // guarded by monitor
    private var inFlight = 0            // calls inside chat/countTokens, guarded by monitor
    private var current: ChatCall? = null // the chat running natively right now, guarded by monitor

    private fun <T> onNativeThread(block: () -> T): T = try {
        executor.submit<T> { block() }.get()
    } catch (e: ExecutionException) {
        throw (e.cause ?: e)
    }

    private fun enter() = synchronized(monitor) { check(!closed) { "model is closed" }; inFlight++ }
    private fun leave() = synchronized(monitor) { inFlight--; monitor.notifyAll() }

    /**
     * Runs one turn; blocks until it is done. [call] lets the caller interrupt this turn and no other, see [interrupt].
     * While waiting for an earlier turn to finish, [cancelled] is polled; when it returns true the wait is abandoned
     * with a CancellationException. [onStart] runs once this turn owns the model, just before generation; it may throw to give up.
     */
    fun chat(
        messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean,
        call: ChatCall = ChatCall(), cancelled: () -> Boolean = { false }, onStart: () -> Unit = {}, onPiece: PieceCallback,
    ): String {
        enter()
        try {
            while (!turn.tryLock(25, TimeUnit.MILLISECONDS)) {
                if (cancelled()) throw CancellationException("cancelled while waiting for the model")
            }
            try {
                synchronized(monitor) {
                    check(!closed) { "model is closed" }
                    current = call
                    api.clearInterrupt(handle)   // nothing can interrupt us yet: only a registered call can be interrupted
                }
                try {
                    onStart()
                    return onNativeThread { api.chat(handle, messagesJson, toolsJson, temperature, maxTokens, think, onPiece) }
                } finally {
                    synchronized(monitor) { current = null; api.clearInterrupt(handle) }
                }
            } finally {
                turn.unlock()
            }
        } finally {
            leave()
        }
    }

    /** Prompt size in tokens for these messages and tools (waits for a running chat to finish first); -1 if it cannot tell. */
    fun countTokens(messagesJson: String, toolsJson: String, think: Boolean): Int {
        enter()
        try {
            return onNativeThread { api.countTokens(handle, messagesJson, toolsJson, think) }
        } finally {
            leave()
        }
    }

    /**
     * Stops the running chat. With [call], only if that call is the one running; without, whatever is running.
     * A no-op when nothing runs or the model is closed.
     */
    fun interrupt(call: ChatCall? = null) {
        synchronized(monitor) {
            if (freed) return
            val running = current ?: return
            if (call == null || call === running) api.interrupt(handle)
        }
    }

    /** Interrupts the running chat, waits for it (and anything queued) to end, then frees the model. Safe to call twice. */
    override fun close() {
        synchronized(monitor) {
            if (closed) return
            closed = true
            // An interrupt that lands just before native generation starts is lost, so repeat it until the chat is gone.
            while (inFlight > 0) {
                if (current != null) api.interrupt(handle)
                try { monitor.wait(50) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); break }
            }
        }
        try {
            onNativeThread { api.free(handle) }
        } finally {
            synchronized(monitor) { freed = true }
            executor.shutdown()
        }
    }
}

/**
 * Runs one chat turn on the phone for the agent loop. The model's own chat template turns the messages (and the
 * tools) into a prompt, and the reply comes back already split into reasoning, text and tool calls.
 * [maxTokens] and [think] are kept for source compatibility; each call takes them from its GenOptions.
 */
class LlamaModelClient(
    private val engine: LlamaEngine,
    private val temperature: Float = 0.7f,
    @Suppress("unused") private val maxTokens: Int = 1024,
    @Suppress("unused") private val think: Boolean = false,
) : ModelClient {
    @Volatile private var lastThink = false

    override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
        lastThink = options.think
        val raw = coroutineScope {
            val call = ChatCall()
            // Generation blocks a thread and cannot see coroutine cancellation, so a watcher turns "cancelled" into an
            // interrupt. (invokeOnCompletion would only fire once the blocked call returned, which is too late.) The
            // interrupt is addressed to this call: if it already ended, or another caller's turn is running, nothing happens.
            val watcher = launch(Dispatchers.Default) {
                try { awaitCancellation() } finally { engine.interrupt(call) }
            }
            try {
                withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    try {
                        engine.chat(
                            toJson(messages), JsonArray(tools).toString(), temperature, options.maxTokens, options.think,
                            call = call,
                            cancelled = { !job.isActive },
                            onStart = { if (!job.isActive) throw CancellationException("cancelled before the model started") },
                        ) { channel, piece ->
                            if (job.isActive) {
                                if (channel == CHANNEL_REASONING) onReasoning(piece) else onText(piece)
                                true
                            } else false
                        }
                    } catch (e: EngineException) {
                        throw IOException(e.message ?: "the model failed", e)
                    }
                }
            } finally {
                watcher.cancel()
            }
        }
        coroutineContext.ensureActive()
        return parseResult(raw)
    }

    override suspend fun countTokens(messages: List<Message>, tools: List<JsonObject>): Int? = withContext(Dispatchers.IO) {
        try {
            engine.countTokens(toJson(messages), JsonArray(tools).toString(), lastThink).takeIf { it >= 0 }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    companion object {
    
        /** OpenAI-style messages: the shape llama.cpp's chat templates expect. */
        fun toJson(messages: List<Message>): String = buildJsonArray {
            for (m in messages) add(buildJsonObject {
                put("role", m.role)
                put("content", m.content)
                if (!m.toolCalls.isNullOrEmpty()) put("tool_calls", buildJsonArray {
                    for (c in m.toolCalls!!) add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", c.function.name)
                            put("arguments", c.function.arguments.toString())
                        })
                    })
                })
                if (m.role == "tool") m.toolName?.let { put("name", it) }
            })
        }.toString()

        fun parseResult(raw: String): ModelReply {
            val obj = try { Json.parseToJsonElement(raw).jsonObject } catch (e: Exception) {
                throw IOException("unexpected reply from the model engine: ${raw.take(80)}")
            }
            obj["error"]?.jsonPrimitive?.contentOrNull?.let { throw IOException(it) }
            val content = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val calls = (obj["tool_calls"] as? JsonArray).orEmpty().mapNotNull { el ->
                val c = el.jsonObject
                val name = c["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                ToolCall(FunctionCall(name, argumentsOf(c["arguments"])))
            }
            return ModelReply(
                Message.assistant(content, calls.ifEmpty { null }),
                promptTokens = obj["prompt_tokens"]?.jsonPrimitive?.intOrNull,
                completionTokens = obj["completion_tokens"]?.jsonPrimitive?.intOrNull,
                promptMs = obj["prompt_ms"]?.jsonPrimitive?.longOrNull,
                genMs = obj["gen_ms"]?.jsonPrimitive?.longOrNull,
                stop = when (obj["stop"]?.jsonPrimitive?.contentOrNull) {
                    "eos" -> StopReason.EOS
                    "stop" -> StopReason.STOP
                    "length" -> StopReason.LENGTH
                    "abort" -> StopReason.ABORT
                    else -> null
                },
                reasoning = obj["reasoning"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                cachedTokens = obj["cached_tokens"]?.jsonPrimitive?.intOrNull,
            )
        }

        /** Arguments arrive as a JSON string (OpenAI style) or already as an object; the loop wants an object. */
        private fun argumentsOf(el: JsonElement?): JsonElement = when (el) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> el
            is JsonPrimitive -> if (el.isString) runCatching { Json.parseToJsonElement(el.content) }.getOrDefault(JsonObject(emptyMap())) else el
            else -> el
        }
    }
}
