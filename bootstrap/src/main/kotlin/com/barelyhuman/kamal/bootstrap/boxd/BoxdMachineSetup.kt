package com.barelyhuman.kamal.bootstrap.boxd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class BoxdSetupException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class BoxdSpec(
    val name: String,
    val size: BoxdSize = BoxdSize(2, 8),
    /** The folder agents work in, as an absolute path. Created during setup. */
    val workspaceRoot: String = "/home/boxd/kamal",
    /** Which region the machine is created in: [BoxdApi] must already be bound to that region's endpoint. Kept with the result. */
    val region: String = BoxdRegion.FRANKFURT.id,
)

/** [region] must be kept with the machine: later calls (and deleting it) have to go to that region's endpoint. */
data class BoxdResult(val machineId: String, val name: String, val url: String, val workspaceRoot: String, val region: String)

/** How long to wait for each stage before giving up. */
data class BoxdTimeouts(val startMs: Long = 5 * 60_000, val pollMs: Long = 4_000, val execMs: Long = 60_000)

/**
 * Creates a boxd machine and prepares its workspace folder. No SSH, no cloud-init, no runner.
 *
 * Money safety: the machine is created with a short delete-after lease that boxd itself enforces, so even a
 * killed app cannot leave it billing. The lease is cleared only once the workspace works. If anything fails
 * or the person cancels, the machine is destroyed, and if even that fails the message names it.
 */
class BoxdMachineSetup(
    private val api: BoxdApi,
    private val timeouts: BoxdTimeouts = BoxdTimeouts(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Called when a machine could not be destroyed, so the app can remember it and keep trying. */
    private val onUndeleted: (String) -> Unit = {},
    private val leaseSecs: Long = 30 * 60,
    private val deleteBackoffMs: Long = 3_000,
) {
    suspend fun create(spec: BoxdSpec, progress: (String) -> Unit = {}): BoxdResult {
        validate(spec)
        val say: (String) -> Unit = { runCatching { progress(it) } }
        var id: String? = null
        try {
            say("Checking the boxd key")
            api.whoami()
            say("Creating the machine at boxd")
            val created = try {
                api.createMachine(spec.name, spec.size, leaseSecs)
            } catch (e: BoxdException) {
                if (e.code in DEFINITIVE) throw e
                // The request may have reached boxd before the answer was lost, so a machine could exist that we
                // never learned the id of. The lease bounds the cost; say so rather than pretend nothing happened.
                throw BoxdSetupException(
                    "${e.message}\nA machine named ${spec.name} may have been created. It deletes itself within ${leaseSecs / 60} minutes; " +
                        "delete it in boxd if you see it.", e,
                )
            }
            id = created.id
            say("Machine created; waiting for it to start")
            val machine = awaitRunning(created.id)
            say("Preparing the workspace folder")
            val probe = try {
                withTimeout(timeouts.execMs) { api.exec(created.id, "mkdir -p ${shellQuote(spec.workspaceRoot)} && test -w ${shellQuote(spec.workspaceRoot)} && echo ok") }
            } catch (e: TimeoutCancellationException) {
                throw BoxdSetupException("The new machine did not answer within ${timeouts.execMs / 1000} seconds.", e)
            }
            if (probe.exitCode != 0 || probe.output.trim() != "ok") {
                throw BoxdSetupException("The workspace folder ${spec.workspaceRoot} could not be prepared (exit ${probe.exitCode}).")
            }
            try {
                api.clearDeleteAfter(created.id)
            } catch (e: BoxdException) {
                if (e.code == BoxdStatus.NOT_FOUND) throw BoxdSetupException("The machine was already removed by its time limit before setup finished. Try again.", e)
                throw e
            }
            return BoxdResult(created.id, machine.name, machine.httpsUrl, spec.workspaceRoot, spec.region)
        } catch (e: CancellationException) {
            id?.let { m -> withContext(NonCancellable) { say(cleanUp(m)) } }
            throw e
        } catch (e: Exception) {
            val note = id?.let { m -> withContext(NonCancellable) { cleanUp(m) } }
            val why = when (e) {
                is BoxdException, is BoxdSetupException -> e.message
                else -> "Setup failed: ${e.message ?: e::class.simpleName}"
            }
            throw BoxdSetupException(listOfNotNull(why, note).joinToString("\n"), e)
        }
    }

    private fun validate(spec: BoxdSpec) {
        if (!NAME.matches(spec.name)) throw BoxdSetupException("Machine names use lowercase letters, digits and dashes (1 to 63 characters, not starting or ending with a dash).")
        val r = spec.workspaceRoot
        if (!r.startsWith("/") || r.any { it == '\u0000' || it == '\n' || it == '\r' }) throw BoxdSetupException("The workspace folder must be an absolute path.")
    }

    private suspend fun awaitRunning(id: String): BoxdMachine {
        val deadline = now() + timeouts.startMs
        var last: String? = null
        while (now() < deadline) {
            try {
                val m = api.machine(id)
                if (m.running) return m
                if (m.status in TERMINAL) throw BoxdSetupException("The machine ended up '${m.status}' instead of starting.")
            } catch (e: BoxdException) {
                if (e.code == BoxdStatus.UNAUTHENTICATED || e.code == BoxdStatus.PERMISSION_DENIED) throw e
                last = e.message
            }
            sleep(timeouts.pollMs)
        }
        throw BoxdSetupException("The machine did not start within ${timeouts.startMs / 60_000} minutes${last?.let { " ($it)" } ?: ""}.")
    }

    private suspend fun cleanUp(id: String): String {
        var reason = ""
        for (attempt in 1..DELETE_ATTEMPTS) {
            try {
                api.destroyMachine(id)
                return "The new machine was deleted again, so it will not be billed."
            } catch (e: Exception) {
                reason = e.message ?: e::class.simpleName.orEmpty()
                if (e is BoxdException && (e.code == BoxdStatus.UNAUTHENTICATED || e.code == BoxdStatus.PERMISSION_DENIED)) break
                if (attempt < DELETE_ATTEMPTS) sleep(deleteBackoffMs * attempt)
            }
        }
        onUndeleted(id)
        return "I could not delete the new machine automatically ($reason). Delete machine $id in boxd to stop being charged; it also deletes itself within ${leaseSecs / 60} minutes."
    }

    private fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private companion object {
        const val DELETE_ATTEMPTS = 4
        val NAME = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
        val TERMINAL = setOf("failed", "error", "stopped", "destroyed", "deleted")
        val DEFINITIVE = setOf(BoxdStatus.RESOURCE_EXHAUSTED, BoxdStatus.INVALID_ARGUMENT, BoxdStatus.PERMISSION_DENIED, BoxdStatus.UNAUTHENTICATED, BoxdStatus.FAILED_PRECONDITION)
    }
}
