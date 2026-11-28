package com.barelyhuman.mobileollama.agent.eval

import com.barelyhuman.mobileollama.agent.AgentConfig
import com.barelyhuman.mobileollama.agent.AgentEvent
import com.barelyhuman.mobileollama.agent.AgentLoop
import com.barelyhuman.mobileollama.agent.Approver
import com.barelyhuman.mobileollama.agent.DefaultPrompt
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.PermissionPolicy
import com.barelyhuman.mobileollama.agent.ToolRegistry
import com.barelyhuman.mobileollama.agent.Workspace
import com.barelyhuman.mobileollama.agent.fileTools
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files

@Serializable
data class EvalRecord(
    val scenario: String,
    val model: String,
    val heldOut: Boolean,
    val passed: Boolean,
    val detail: String,
    val finishReason: String,
    val steps: Int,
    val toolCalls: Int,
    /** Tool calls that came back as errors: bad args, unknown tool, missing read, etc. */
    val toolErrors: Int,
    val completionTokens: Int,
    val durationMs: Long,
    val transcript: List<Message>,
)

object EvalRunner {
    suspend fun run(scenario: Scenario, model: ModelClient, modelName: String, config: (String) -> AgentConfig = ::defaultConfig): EvalRecord {
        val dir = Files.createTempDirectory("eval-${scenario.name}-").toFile()
        try {
            for ((path, content) in scenario.files) File(dir, path).apply { parentFile.mkdirs(); writeText(content) }
            val ws = Workspace(dir)
            val loop = AgentLoop(model, ToolRegistry(fileTools(ws)), PermissionPolicy(Approver.AllowAll), config("workspace"))
            var calls = 0
            var errors = 0
            var tokens = 0
            val started = System.nanoTime()
            val result = loop.run(listOf(Message.user(scenario.prompt))) { e ->
                when (e) {
                    is AgentEvent.ToolFinished -> { calls++; if (e.result.isError) errors++ }
                    is AgentEvent.Usage -> tokens += e.completionTokens ?: 0
                    else -> Unit
                }
            }
            val answer = result.messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
            val check = scenario.check(dir, answer)
            return EvalRecord(
                scenario = scenario.name, model = modelName, heldOut = scenario.heldOut,
                passed = check.passed && result.error == null,
                detail = result.error ?: check.detail.take(500),
                finishReason = result.reason.name, steps = result.steps, toolCalls = calls, toolErrors = errors,
                completionTokens = tokens, durationMs = (System.nanoTime() - started) / 1_000_000,
                transcript = result.messages,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    fun defaultConfig(workspaceName: String) = AgentConfig(DefaultPrompt.build(workspaceName))
}
