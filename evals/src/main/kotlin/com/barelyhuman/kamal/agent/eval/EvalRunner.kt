package com.barelyhuman.kamal.agent.eval

import com.barelyhuman.kamal.agent.AgentConfig
import com.barelyhuman.kamal.agent.AgentEvent
import com.barelyhuman.kamal.agent.AgentLoop
import com.barelyhuman.kamal.agent.AgentResult
import com.barelyhuman.kamal.agent.Approver
import com.barelyhuman.kamal.agent.DefaultPrompt
import com.barelyhuman.kamal.agent.InMemoryMemory
import com.barelyhuman.kamal.agent.Message
import com.barelyhuman.kamal.agent.ModelClient
import com.barelyhuman.kamal.agent.PermissionPolicy
import com.barelyhuman.kamal.agent.ToolRegistry
import com.barelyhuman.kamal.agent.RemoteToolbox
import com.barelyhuman.kamal.agent.Tool
import com.barelyhuman.kamal.agent.Workspace
import com.barelyhuman.kamal.runner.RunnerServer
import com.barelyhuman.kamal.agent.fileTools
import com.barelyhuman.kamal.agent.memoryTools
import com.barelyhuman.kamal.agent.webTools
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.util.UUID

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
        val base = Files.createTempDirectory("eval-${scenario.name}-").toFile()
        val dir = if (scenario.shell) File(base, "ws").also { it.mkdirs() } else base
        var server: RunnerServer? = null
        try {
            for ((path, content) in scenario.files) File(dir, path).apply { parentFile.mkdirs(); writeText(content) }
            scenario.setup?.let { cmd ->
                val (code, out) = dir.sh(cmd)
                check(code == 0) { "${scenario.name}: setup failed (exit $code): $out" }
            }
            val memory = InMemoryMemory(scenario.initialMemory)
            val workTools: List<Tool> = if (scenario.shell) {
                // Real remote path: the tools run in a runner process and the agent calls them over HTTP.
                val token = UUID.randomUUID().toString() + UUID.randomUUID().toString()
                server = RunnerServer(token, base, host = "127.0.0.1", port = 0).start()
                RemoteToolbox("http://127.0.0.1:${server.boundPort}", token, "ws").tools()
            } else fileTools(Workspace(dir))
            val config = AgentConfig(
                systemPrompt = DefaultPrompt.build("workspace", memory.read(), scenario.shell),
                systemPromptProvider = { DefaultPrompt.build("workspace", memory.read(), scenario.shell) },
                contextCharBudget = scenario.contextCharBudget ?: AgentConfig("").contextCharBudget,
            )
            val web = scenario.webStub?.let { webTools({ "eval-key" }, it) }.orEmpty()
            val loop = AgentLoop(model, ToolRegistry(workTools + memoryTools(memory) + web), PermissionPolicy(Approver.AllowAll), config)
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
            server?.stop()
            base.deleteRecursively()
        }
    }

}
