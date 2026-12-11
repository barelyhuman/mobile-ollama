package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.agent.Tool

/**
 * The agent's tools for a thread on a boxd machine: files and a shell, all run through [BoxdApi.exec], working in
 * `<workspaceRoot>/<threadId>`. STUB: the real tools are being written.
 */
class BoxdToolbox(
    private val api: BoxdApi,
    private val machineId: String,
    private val workspaceRoot: String,
    private val threadId: String,
) {
    suspend fun tools(): List<Tool> = emptyList()
}
