package com.barelyhuman.kamal.assistant

sealed interface Decision {
    data object Allow : Decision
    data class Deny(val reason: String = "denied by user") : Decision
}

/** Asked before any tool that is not read-only. The app shows a sheet; evals and tests auto-answer. */
fun interface Approver {
    suspend fun approve(tool: Tool, args: Args): Decision

    companion object {
        val AllowAll = Approver { _, _ -> Decision.Allow }
        val DenyAll = Approver { _, _ -> Decision.Deny() }
    }
}

/** Tools whose output is untrusted page content. */
val WEB_TOOL_NAMES = setOf("web_search", "web_fetch")

/** Set when web_search or web_fetch returns real page content into the transcript. */
class TaintState {
    @Volatile private var tainted = false
    fun isTainted(): Boolean = tainted
    fun mark() { tainted = true }
    fun reset() { tainted = false }
}

class PermissionPolicy(
    private val approver: Approver,
    /** When true, non-read-only tools skip the prompt unless [taint] is set (untrusted web content in context). */
    private val alwaysAllow: () -> Boolean = { false },
    val taint: TaintState = TaintState(),
) {
    suspend fun check(tool: Tool, args: Args): Decision {
        if (tool.readOnly) return Decision.Allow
        if (alwaysAllow() && !taint.isTainted()) return Decision.Allow
        return approver.approve(tool, args)
    }
}
