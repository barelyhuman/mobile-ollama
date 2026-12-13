package com.barelyhuman.kamal.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class ParamType(val json: String) { STRING("string"), INTEGER("integer"), BOOLEAN("boolean") }

/** Tool parameters are deliberately flat: open models handle primitives far better than nested schemas. */
data class Param(
    val name: String,
    val type: ParamType,
    val description: String = "",
    val required: Boolean = true,
)

class ToolException(message: String) : Exception(message)

data class ToolResult(val output: String, val isError: Boolean = false)

interface Tool {
    val name: String
    val description: String
    val params: List<Param>

    /** Read-only tools run without asking. Everything else goes through the permission policy. */
    val readOnly: Boolean

    suspend fun execute(args: Args): ToolResult

    fun signature(): String = params.joinToString(", ", "$name(", ")") {
        "${it.name}${if (it.required) "" else "?"}: ${it.type.json}"
    }

    fun spec(): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    for (p in params) putJsonObject(p.name) {
                        put("type", p.type.json)
                        if (p.description.isNotBlank()) put("description", p.description)
                    }
                }
                putJsonArray("required") { params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) } }
            }
        }
    }
}

/** Arguments after validation and coercion against a tool's declared params. */
class Args(private val values: Map<String, Any>) {
    fun string(name: String): String = values[name] as String
    fun stringOrNull(name: String): String? = values[name] as String?
    fun intOrNull(name: String): Int? = values[name] as Int?
    fun boolean(name: String, default: Boolean = false): Boolean = values[name] as Boolean? ?: default
    fun toMap(): Map<String, Any> = values
}

class ToolRegistry(tools: List<Tool>) {
    private val byName = tools.associateBy { it.name }
    val all: List<Tool> get() = byName.values.toList()
    val names: Set<String> get() = byName.keys
    operator fun get(name: String): Tool? = byName[name]
    fun specs(): List<JsonObject> = all.map { it.spec() }
}

sealed interface ArgsResult {
    data class Ok(val args: Args, val normalized: JsonObject) : ArgsResult
    data class Invalid(val message: String) : ArgsResult
}

/**
 * Open models regularly send arguments as a JSON *string*, as strings instead of numbers, or with
 * extra keys. Repair what is safely repairable; otherwise explain the expected signature so the
 * model can correct itself on the next turn.
 */
fun validateArgs(tool: Tool, raw: JsonElement): ArgsResult {
    val expected = "Expected: ${tool.signature()}"
    val obj: JsonObject = when {
        raw is JsonObject -> raw
        raw is JsonPrimitive && raw.isString ->
            runCatching { AgentJson.parseToJsonElement(raw.content) as? JsonObject }.getOrNull()
                ?: return ArgsResult.Invalid("error: arguments must be a JSON object. $expected")
        else -> return ArgsResult.Invalid("error: arguments must be a JSON object. $expected")
    }.let { resolveAliases(tool, it) }
    val values = mutableMapOf<String, Any>()
    for (p in tool.params) {
        val el = obj[p.name]
        if (el == null || (el is JsonPrimitive && el.contentOrNull == null)) {
            if (p.required) return ArgsResult.Invalid("error: missing '${p.name}'. $expected")
            continue
        }
        if (el is JsonObject || el is JsonArray) {
            return ArgsResult.Invalid("error: '${p.name}' must be a ${p.type.json}, not a nested value. $expected")
        }
        val prim = el as JsonPrimitive
        values[p.name] = when (p.type) {
            ParamType.STRING -> prim.content
            ParamType.INTEGER -> prim.content.toIntOrNull()
                ?: prim.content.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toInt()
                ?: return ArgsResult.Invalid("error: '${p.name}' must be an integer, got '${prim.content}'. $expected")
            ParamType.BOOLEAN -> prim.booleanOrNull
                ?: prim.content.lowercase().toBooleanStrictOrNull()
                ?: return ArgsResult.Invalid("error: '${p.name}' must be true or false. $expected")
        }
    }
    return ArgsResult.Ok(Args(values), obj)
}

/**
 * Argument names other agent harnesses use for the same thing. Open models trained on those send them here and
 * then get "missing 'path'" for a call that was otherwise right.
 */
private val PARAM_ALIASES: Map<String, List<String>> = mapOf(
    "path" to listOf("file_path", "filepath", "file", "filename"),
    "old_string" to listOf("old_str", "old_text"),
    "new_string" to listOf("new_str", "new_text"),
    "command" to listOf("cmd"),
)

/** Renames an alias to the declared name only when the tool has no param of that name and exactly one alias is present. */
private fun resolveAliases(tool: Tool, obj: JsonObject): JsonObject {
    val declared = tool.params.map { it.name }.toSet()
    var out = obj
    for ((canonical, aliases) in PARAM_ALIASES) {
        if (canonical !in declared || canonical in out) continue
        val present = aliases.filter { it in out && it !in declared }
        if (present.size != 1) continue
        out = JsonObject(out.mapKeys { (k, _) -> if (k == present[0]) canonical else k })
    }
    return out
}
