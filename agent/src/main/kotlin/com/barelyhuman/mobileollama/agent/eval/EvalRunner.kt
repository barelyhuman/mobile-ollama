package com.barelyhuman.mobileollama.agent.eval

import com.barelyhuman.mobileollama.agent.AgentConfig
import com.barelyhuman.mobileollama.agent.AgentEvent
import com.barelyhuman.mobileollama.agent.AgentLoop
import com.barelyhuman.mobileollama.agent.AgentResult
import com.barelyhuman.mobileollama.agent.Approver
import com.barelyhuman.mobileollama.agent.DefaultPrompt
import com.barelyhuman.mobileollama.agent.InMemoryMemory
import com.barelyhuman.mobileollama.agent.Message
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.PermissionPolicy
import com.barelyhuman.mobileollama.agent.ToolRegistry
import com.barelyhuman.mobileollama.agent.Workspace
import com.barelyhuman.mobileollama.agent.fileTools
import com.barelyhuman.mobileollama.agent.memoryTools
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
    suspend fun run(scenario: Scenario, model: ModelClient, modelName: String): EvalRecord {
        val dir = Files.createTempDirectory("eval-${scenario.name}-").toFile()
        try {
            for ((path, content) in scenario.files) File(dir, path).apply { parentFile.mkdirs(); writeText(content) }
            val ws = Workspace(dir)
            val memory = InMemoryMemory(scenario.initialMemory)
            val config = AgentConfig(
                systemPrompt = DefaultPrompt.build("workspace", memory.read()),
                systemPromptProvider = { DefaultPrompt.build("workspace", memory.read()) },
                contextCharBudget = scenario.contextCharBudget ?: AgentConfig("").contextCharBudget,
            )
            val loop = AgentLoop(model, ToolRegistry(fileTools(ws) + memoryTools(memory)), PermissionPolicy(Approver.AllowAll), config)
            var calls = 0
            var errors = 0
            var tokens = 0
            var steps = 0
            val started = System.nanoTime()
            var history = emptyList<Message>()
            var result: AgentResult? = null
            for (turn in listOf(scenario.prompt) + scenario.followUps) {
                val r = loop.run(history + Message.user(turn)) { e ->
                    when (e) {
                        is AgentEvent.ToolFinished -> { calls++; if (e.result.isError) errors++ }
                        is AgentEvent.Usage -> tokens += e.completionTokens ?: 0
                        else -> Unit
                    }
                }
                steps += r.steps
                result = r
                history = r.messages.filter { it.role != "system" }
                if (r.error != null) break
            }
            val last = result!!
            val answer = last.messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
            val taskCheck = scenario.check(dir, answer)
            val memoryCheck = scenario.memoryCheck?.invoke(memory.read())
            val check = CheckResult(
                taskCheck.passed && (memoryCheck?.passed ?: true),
                if (memoryCheck != null && !memoryCheck.passed) "notes: ${memoryCheck.detail}" else taskCheck.detail,
            )
            return EvalRecord(
                scenario = scenario.name, model = modelName, heldOut = scenario.heldOut,
                passed = check.passed && last.error == null,
                detail = last.error ?: check.detail.take(500),
                finishReason = last.reason.name, steps = steps, toolCalls = calls, toolErrors = errors,
                completionTokens = tokens, durationMs = (System.nanoTime() - started) / 1_000_000,
                transcript = result.messages,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

}
