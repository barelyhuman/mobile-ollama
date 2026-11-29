package com.barelyhuman.mobileollama.agent

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Fallback for models that print a tool call as text instead of using native tool_calls:
 * `<tool_call>{...}</tool_call>`, a fenced json block, or a bare JSON object. Only calls to
 * known tools are accepted, so ordinary JSON in an answer is left alone.
 */
object TextToolCalls {
    private val tagged = Regex("<tool_call>\\s*(.*?)\\s*</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val fenced = Regex("```(?:json|tool_call)?\\s*(\\{.*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL)

    /** Returns the remaining text and the extracted calls, or null if the text holds no valid call. */
    fun extract(text: String, knownTools: Set<String>): Pair<String, List<ToolCall>>? {
        val calls = mutableListOf<ToolCall>()
        var rest = text
        for (pattern in listOf(tagged, fenced)) {
            rest = pattern.replace(rest) { m ->
                val call = parse(m.groupValues[1], knownTools)
                if (call != null) { calls += call; "" } else m.value
            }
        }
        if (calls.isEmpty() && rest.trim().startsWith("{")) {
            parse(rest.trim(), knownTools)?.let { calls += it; rest = "" }
        }
        return if (calls.isEmpty()) null else rest.trim() to calls
    }

    private fun parse(candidate: String, knownTools: Set<String>): ToolCall? {
        val obj = runCatching { AgentJson.parseToJsonElement(candidate).jsonObject }.getOrNull() ?: return null
        val fn = (obj["function"] as? JsonObject) ?: obj
        val name = listOf("name", "tool", "tool_name").firstNotNullOfOrNull { (fn[it] as? JsonPrimitive)?.contentOrNull }
            ?: return null
        if (name !in knownTools) return null
        val args: JsonElement = listOf("arguments", "parameters", "args", "input").firstNotNullOfOrNull { fn[it] }
            ?: JsonObject(emptyMap())
        return ToolCall(FunctionCall(name, args))
    }
}
