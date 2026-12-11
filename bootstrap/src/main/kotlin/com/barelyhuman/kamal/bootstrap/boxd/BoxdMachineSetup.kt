package com.barelyhuman.kamal.bootstrap.boxd

import com.barelyhuman.kamal.bootstrap.digitalocean.SetupTimeouts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class BoxdSetupException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class BoxdSpec(
    val name: String,
    val size: BoxdSize = BoxdSize(2, 8),
    /** The folder agents work in. Created during setup. */
    val workspaceRoot: String = "/home/boxd/kamal",
)

data class BoxdResult(val machineId: String, val name: String, val url: String, val workspaceRoot: String)

/**
 * Creates a boxd machine and prepares its workspace folder. No SSH, no cloud-init, no runner.
 *
 * Money safety: the machine is created with a short delete-after lease that boxd itself enforces, so even a
 * killed app cannot leave it billing. The lease is cleared only once the workspace works. If anything fails
 * or the person cancels, the machine is destroyed, and if even that fails the message names it.
 */
class BoxdMachineSetup(
    private val api: BoxdApi,
    private val timeouts: SetupTimeouts = SetupTimeouts(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Called when a machine could not be destroyed, so the app can remember it and keep trying. */
    private val onUndeleted: (String) -> Unit = {},
    private val leaseSecs: Long = 30 * 60,
    private val deleteBackoffMs: Long = 3_000,
) {
    suspend fun create(spec: BoxdSpec, progress: (String) -> Unit = {}): BoxdResult {
        var id: String? = null
        try {
            progress("Checking the boxd key")
            api.whoami()
            progress("Creating the machine at boxd")
            val created = api.createMachine(spec.name, spec.size, leaseSecs)
            id = created.id
            progress("Machine created (${created.name}); waiting for it to start")
            val machine = awaitRunning(created.id)
            progress("Preparing the workspace folder")
            val root = shellQuote(spec.workspaceRoot)
            val probe = api.exec(created.id, "mkdir -p $root && test -w $root && echo ok")
            if (probe.exitCode != 0 || !probe.output.contains("ok")) {
                throw BoxdSetupException("The workspace folder ${spec.workspaceRoot} could not be prepared (exit ${probe.exitCode}).")
            }
            api.clearDeleteAfter(created.id)
            return BoxdResult(created.id, machine.name, machine.httpsUrl, spec.workspaceRoot)
        } catch (e: CancellationException) {
            id?.let { m -> withContext(NonCancellable) { progress(cleanUp(m)) } }
            throw e
        } catch (e: Exception) {
            val note = id?.let { cleanUp(it) }
            val why = when (e) {
                is BoxdException, is BoxdSetupException -> e.message
                else -> "Setup failed: ${e.message ?: e::class.simpleName}"
            }
            throw BoxdSetupException(listOfNotNull(why, note).joinToString("\n"), e)
        }
    }

    private suspend fun awaitRunning(id: String): BoxdMachine {
        val deadline = now() + timeouts.startMs
        var last: String? = null
        while (now() < deadline) {
            try {
                val m = api.machine(id)
                if (m.running) return m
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

    private companion object { const val DELETE_ATTEMPTS = 4 }
}
