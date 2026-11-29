package com.barelyhuman.mobileollama.agent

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

class PermissionPolicy(private val approver: Approver) {
    suspend fun check(tool: Tool, args: Args): Decision =
        if (tool.readOnly) Decision.Allow else approver.approve(tool, args)
}
