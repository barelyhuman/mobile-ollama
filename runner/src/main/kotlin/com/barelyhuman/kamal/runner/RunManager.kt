package com.barelyhuman.kamal.runner

import com.barelyhuman.kamal.agent.AgentConfig
import com.barelyhuman.kamal.agent.AgentEvent
import com.barelyhuman.kamal.agent.AgentLoop
import com.barelyhuman.kamal.agent.Approver
import com.barelyhuman.kamal.agent.DefaultPrompt
import com.barelyhuman.kamal.agent.Decision
import com.barelyhuman.kamal.agent.FinishReason
import com.barelyhuman.kamal.agent.InMemoryMemory
import com.barelyhuman.kamal.agent.Message
import com.barelyhuman.kamal.agent.ModelClient
import com.barelyhuman.kamal.agent.ModelOptions
import com.barelyhuman.kamal.agent.OllamaModelClient
import com.barelyhuman.kamal.agent.PendingAction
import com.barelyhuman.kamal.agent.PermissionPolicy
import com.barelyhuman.kamal.agent.RunSnapshot
import com.barelyhuman.kamal.agent.RunStatus
import com.barelyhuman.kamal.agent.StartRun
import com.barelyhuman.kamal.agent.Tool
import com.barelyhuman.kamal.agent.ToolActivity
import com.barelyhuman.kamal.agent.ToolRegistry
import com.barelyhuman.kamal.agent.describeToolCall
import com.barelyhuman.kamal.agent.memoryTools
import com.barelyhuman.kamal.agent.webTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Builds the model for a run. Tests replace this with a scripted model. */
fun interface ModelFactory {
    fun create(run: StartRun): ModelClient

    companion object {
        val Ollama = ModelFactory { r -> OllamaModelClient(r.baseUrl, r.model, r.apiKey, ModelOptions(numCtx = r.numCtx, temperature = r.temperature)) }
    }
}

/**
 * Hosts one agent run per workspace, so a run carries on when the phone goes away. The phone only starts it, answers
 * approvals and reads [RunSnapshot]s. A finished run's final state stays until the next run in that workspace starts,
 * so a phone that was off overnight still gets the whole transcript. (Runs live in memory: restarting the runner
 * loses them, and the phone then shows the thread as interrupted.)
 */
class RunManager(
    private val scope: CoroutineScope,
    private val toolsFor: (workspace: String) -> List<Tool>,
    private val models: ModelFactory = ModelFactory.Ollama,
) {
    private val runs = ConcurrentHashMap<String, HostedRun>()

    /** Starts a run, or returns false if one is already going in this workspace. */
    fun start(workspace: String, request: StartRun): Boolean {
        val run = HostedRun(request.history, request.notes, request.alwaysAllow)
        synchronized(this) {
            val existing = runs[workspace]
            if (existing != null && !existing.finished) return false
            runs[workspace] = run
        }
        // The key stays in this closure for the length of the run. The HostedRun never holds it.
        run.job = scope.launch { drive(run, workspace, request) }
        return true
    }

    fun snapshot(workspace: String, from: Int): RunSnapshot? = runs[workspace]?.snapshot(from)

    fun approve(workspace: String, allow: Boolean): Boolean {
        val run = runs[workspace] ?: return false
        return run.approval?.complete(if (allow) Decision.Allow else Decision.Deny()) ?: false
    }

    fun setAlwaysAllow(workspace: String, on: Boolean): Boolean {
        val run = runs[workspace] ?: return false
        run.alwaysAllow = on
        if (on) run.approval?.complete(Decision.Allow) // a request already waiting would otherwise stay waiting
        return true
    }

    fun stop(workspace: String): Boolean {
        val run = runs[workspace] ?: return false
        if (run.finished) return true
        run.stopRequested = true
        run.job?.cancel()
        return true
    }

    fun stopAll() = runs.values.forEach { it.job?.cancel() }

    private suspend fun drive(run: HostedRun, workspace: String, request: StartRun) {
        try {
            val tools = toolsFor(workspace) + memoryTools(run.notes) + webTools({ request.apiKey })
            val loop = AgentLoop(
                model = models.create(request),
                tools = ToolRegistry(tools),
                permissions = PermissionPolicy(
                    approver = Approver { tool, args ->
                        run.ask(tool.name, describeToolCall(tool.name, args.toMap()))
                    },
                    alwaysAllow = { run.alwaysAllow },
                ),
                config = AgentConfig(
                    systemPrompt = DefaultPrompt.build("workspace", run.notes.read(), shell = true),
                    systemPromptProvider = { DefaultPrompt.build("workspace", run.notes.read(), shell = true) },
                    contextCharBudget = request.contextCharBudget,
                ),
            )
            loop.run(request.history) { run.onEvent(it, request.baseUrl) }
        } catch (e: CancellationException) {
            run.finish(RunStatus.Stopped, FinishReason.COMPLETED, null)
            throw e
        } catch (e: Throwable) {
            // Not the model's fault and not expected: say so rather than leaving the phone waiting forever.
            run.finish(RunStatus.Failed, FinishReason.MODEL_ERROR, "the runner failed: ${e.message ?: e::class.simpleName}")
        }
    }

    private class HostedRun(history: List<Message>, notes: String, @Volatile var alwaysAllow: Boolean) {
        var job: Job? = null
        val notes = InMemoryMemory(notes)
        private val transcript = CopyOnWriteArrayList(history)
        @Volatile var stopRequested = false
        @Volatile private var status = RunStatus.Running
        @Volatile private var partial = ""
        @Volatile private var tool: ToolActivity? = null
        @Volatile private var pending: PendingAction? = null
        @Volatile private var finish: FinishReason? = null
        @Volatile private var error: String? = null
        @Volatile var approval: CompletableDeferred<Decision>? = null

        val finished: Boolean get() = status == RunStatus.Completed || status == RunStatus.Failed || status == RunStatus.Stopped

        suspend fun ask(toolName: String, preview: String): Decision {
            val d = CompletableDeferred<Decision>()
            approval = d
            pending = PendingAction(toolName, preview)
            status = RunStatus.WaitingApproval
            try {
                return d.await() // waits as long as it takes: the person may be asleep, and silence is not a "no"
            } finally {
                approval = null
                pending = null
                if (!finished) status = RunStatus.Running
            }
        }

        fun onEvent(e: AgentEvent, baseUrl: String) {
            when (e) {
                is AgentEvent.TextDelta -> partial += e.text
                is AgentEvent.MessageAdded -> {
                    transcript += e.message
                    if (e.message.role == "assistant") partial = ""
                }
                is AgentEvent.ToolStarted -> tool = ToolActivity(e.name, e.args)
                is AgentEvent.ToolFinished -> tool = null
                is AgentEvent.Usage -> Unit
                is AgentEvent.Finished -> {
                    val failed = e.reason != FinishReason.COMPLETED
                    val hint = if (e.reason == FinishReason.MODEL_ERROR) " (the request came from your machine to $baseUrl, not from your phone)" else ""
                    finish(if (failed) RunStatus.Failed else RunStatus.Completed, e.reason, e.error?.plus(hint))
                }
            }
        }

        fun finish(status: RunStatus, reason: FinishReason, error: String?) {
            if (finished) return
            this.finish = reason
            this.error = error
            partial = ""
            tool = null
            pending = null
            this.status = status
        }

        fun snapshot(from: Int): RunSnapshot {
            val total = transcript.size
            val start = from.coerceIn(0, total)
            return RunSnapshot(
                status = status, from = start, messages = transcript.subList(start, total).toList(), total = total,
                partial = partial, tool = tool, pending = pending, notes = notes.read(), finish = finish, error = error,
            )
        }
    }
}
