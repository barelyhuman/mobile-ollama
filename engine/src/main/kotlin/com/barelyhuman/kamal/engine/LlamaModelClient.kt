package com.barelyhuman.kamal.engine

import com.barelyhuman.kamal.assistant.AgentJson
import com.barelyhuman.kamal.assistant.FunctionCall
import com.barelyhuman.kamal.assistant.GenOptions
import com.barelyhuman.kamal.assistant.Message
import com.barelyhuman.kamal.assistant.ModelClient
import com.barelyhuman.kamal.assistant.ModelReply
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** A model held in memory. Loading is slow, so one instance is made per chat model and closed when it is no longer needed. */
class LlamaEngine(private val api: NativeApi, val modelPath: String, contextTokens: Int, threads: Int, val gpu: Boolean = false) : AutoCloseable {
    private val handle: Long = api.load(modelPath, contextTokens, threads, gpu)

    /** What the backends reported while this model loaded (devices found, layers on the GPU). */
    val backendLog: String get() = api.backendLog()
    @Volatile private var closed = false

    fun chat(messagesJson: String, toolsJson: String, temperature: Float, maxTokens: Int, think: Boolean, onPiece: PieceCallback): String {
        check(!closed) { "model is closed" }
        return api.chat(handle, messagesJson, toolsJson, temperature, maxTokens, think, onPiece)
    }

    fun interrupt() { if (!closed) api.interrupt(handle) }

    @Synchronized override fun close() { if (!closed) { closed = true; api.free(handle) } }
}

/**
 * Runs one chat turn on the phone for the agent loop. The model's own chat template turns the messages (and the
 * tools) into a prompt, and the reply comes back already split into text and tool calls.
 */
class LlamaModelClient(
    private val engine: LlamaEngine,
    private val temperature: Float = 0.7f,
    private val maxTokens: Int = 1024,
    private val think: Boolean = false,
) : ModelClient {
    override suspend fun chat(messages: List<Message>, tools: List<JsonObject>, options: GenOptions, onReasoning: (String) -> Unit, onText: (String) -> Unit): ModelReply {
        val raw = coroutineScope {
            val finished = AtomicBoolean(false)
            // Generation blocks a thread and cannot see coroutine cancellation, so a watcher turns "cancelled" into an
            // interrupt. (invokeOnCompletion would only fire once the blocked call returned, which is too late.)
            val watcher = launch(Dispatchers.Default) {
                try { awaitCancellation() } finally { if (!finished.get()) engine.interrupt() }
            }
            try {
                withContext(Dispatchers.IO) {
                    val job = coroutineContext.job
                    try {
                        engine.chat(toJson(messages), JsonArray(tools).toString(), temperature, maxTokens, think) { piece ->
                            if (job.isActive) { onText(piece); true } else false
                        }
                    } catch (e: EngineException) {
                        throw IOException(e.message ?: "the model failed", e)
                    }
                }
            } finally {
                finished.set(true)
                watcher.cancel()
            }
        }
        coroutineContext.ensureActive()
        return parseResult(raw)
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
