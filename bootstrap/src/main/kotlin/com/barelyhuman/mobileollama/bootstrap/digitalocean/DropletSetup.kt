package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.bootstrap.BootstrapException
import com.barelyhuman.mobileollama.bootstrap.BootstrapResult
import com.barelyhuman.mobileollama.bootstrap.HostKeyCheck
import com.barelyhuman.mobileollama.bootstrap.RemoteShell
import com.barelyhuman.mobileollama.bootstrap.RunnerBootstrapper
import com.barelyhuman.mobileollama.bootstrap.RunnerInstall
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.bootstrap.SshException
import com.barelyhuman.mobileollama.bootstrap.SshKeyMaterial
import com.barelyhuman.mobileollama.bootstrap.SshTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** [cause] is the original error, kept so a log shows exactly where it came from. */
class DropletSetupException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class DropletSpec(
    val name: String,
    val region: String,
    val size: String,
    /** A stable Ubuntu LTS: the setup script needs apt and systemd, and OpenJDK 17 is in its repositories. */
    val image: String = "ubuntu-24-04-x64",
)

data class DropletResult(val runner: BootstrapResult, val dropletId: Long, val address: String)

/** How long to wait for each stage before giving up. */
data class SetupTimeouts(val startMs: Long = 5 * 60_000, val sshMs: Long = 8 * 60_000, val pollMs: Long = 4_000)

/**
 * Creates a machine at DigitalOcean and turns it into a workspace, using SSH once.
 *
 * The droplet is created with a login key and a host key that this app just generated (see [CloudInit]), so the
 * connection is verified against a key the app already knows. Once the runner is up the one-time login is
 * removed and sshd is stopped.
 *
 * Money safety: if anything fails after the droplet exists, or the person cancels, the droplet is deleted again,
 * and if even that fails the error says which droplet to delete so it cannot quietly keep billing.
 */
class DropletSetup(
    private val api: DigitalOceanApi,
    private val dist: ByteArray,
    private val connect: (SshTarget, SshAuth, HostKeyCheck) -> RemoteShell,
    private val install: RunnerInstall = RunnerInstall(),
    private val timeouts: SetupTimeouts = SetupTimeouts(),
    // Both keys are used once and thrown away, so 2048 bits is plenty and is several times quicker than 3072 on a phone.
    private val newKey: () -> SshKeyMaterial = { SshKeyMaterial.generate(2048) },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = { System.currentTimeMillis() },
    /** Called when a machine could not be deleted, so the app can remember it and keep trying. */
    private val onUndeleted: (Long) -> Unit = {},
    private val deleteBackoffMs: Long = 3_000,
) {
    suspend fun create(spec: DropletSpec, progress: (String) -> Unit = {}): DropletResult {
        var dropletId: Long? = null
        try {
            progress("Generating one-time keys")
            val login = newKey()
            val host = newKey()
            progress("Creating the machine at DigitalOcean")
            val droplet = api.createDroplet(spec.name, spec.region, spec.size, spec.image, CloudInit.userData(login, host))
            dropletId = droplet.id

            progress("Machine created (droplet ${droplet.id}); waiting for it to start")
            val address = awaitAddress(droplet.id)

            progress("It is running at $address; waiting for it to accept connections")
            val shell = awaitSsh(address, login, host, progress)
            val runner = shell.use {
                val result = RunnerBootstrapper(dist, install).run(it, address, progress)
                progress("Turning SSH off")
                it.exec(LOCK_DOWN, root = true, timeoutSeconds = 60)
                result
            }
            return DropletResult(runner, droplet.id, address)
        } catch (e: CancellationException) {
            // Cancelling cannot throw our own message, so say what happened to the machine in the log.
            dropletId?.let { id -> withContext(NonCancellable) { progress(cleanUp(id)) } }
            throw e
        } catch (e: Exception) {
            val note = dropletId?.let { cleanUp(it) }
            val why = when (e) {
                is DigitalOceanException, is SshException, is BootstrapException, is DropletSetupException -> e.message
                else -> "Setup failed: ${e.message ?: e::class.simpleName}"
            }
            throw DropletSetupException(listOfNotNull(why, note).joinToString("\n"), e)
        }
    }

    private suspend fun awaitAddress(id: Long): String {
        val deadline = now() + timeouts.startMs
        var last: String? = null
        while (now() < deadline) {
            try {
                val d = api.droplet(id)
                if (d.status == "active" && d.publicIpv4 != null) return d.publicIpv4
            } catch (e: DigitalOceanException) {
                if (e.status == 401 || e.status == 403) throw e // a missing permission will not fix itself
                last = e.message
            }
            sleep(timeouts.pollMs)
        }
        throw DropletSetupException("The machine did not start within ${timeouts.startMs / 60_000} minutes${last?.let { " ($it)" } ?: ""}.")
    }

    /** Retries on any SSH failure: the machine is still booting, and cloud-init has not finished installing our keys yet. */
    private suspend fun awaitSsh(address: String, login: SshKeyMaterial, host: SshKeyMaterial, progress: (String) -> Unit): RemoteShell {
        val deadline = now() + timeouts.sshMs
        var last = "no answer"
        var reported: String? = null
        while (now() < deadline) {
            try {
                return connect(
                    SshTarget(address, 22, CloudInit.SETUP_USER),
                    SshAuth.Generated(login.keyPair),
                    // Only the host key we chose is acceptable; anything else is not our machine.
                    HostKeyCheck { _, key -> key.sha256 == host.fingerprint },
                )
            } catch (e: SshException) {
                last = e.message ?: last
                // Say why, but only when the reason changes, so the log shows the story without filling up.
                if (last != reported) { progress("Not ready yet: $last"); reported = last }
            }
            sleep(timeouts.pollMs)
        }
        throw DropletSetupException("Could not log in to the new machine within ${timeouts.sshMs / 60_000} minutes ($last).")
    }

    /** Deleting is retried with growing pauses: the same network trouble that broke setup often breaks the first delete too. */
    private suspend fun cleanUp(id: Long): String {
        var reason = ""
        for (attempt in 1..DELETE_ATTEMPTS) {
            try {
                api.deleteDroplet(id)
                return "The new machine was deleted again, so it will not be billed."
            } catch (e: Exception) {
                reason = e.message ?: e::class.simpleName.orEmpty()
                // A refused token will not start working a few seconds later.
                if (e is DigitalOceanException && (e.status == 401 || e.status == 403)) break
                if (attempt < DELETE_ATTEMPTS) sleep(deleteBackoffMs * attempt)
            }
        }
        onUndeleted(id)
        return "I could not delete the new machine automatically ($reason). Delete droplet $id in the DigitalOcean dashboard to stop being charged."
    }

    private companion object {
        const val DELETE_ATTEMPTS = 4
        // Removes the one-time login right away and stops sshd a few seconds later, after this session has ended.
        val LOCK_DOWN = """
            set -eu
            rm -f /home/${CloudInit.SETUP_USER}/.ssh/authorized_keys
            systemd-run --on-active=15 --unit=mobile-ollama-ssh-off /bin/sh -c 'systemctl disable --now ssh.socket ssh.service >/dev/null 2>&1 || true; pkill -u ${CloudInit.SETUP_USER} || true; userdel -rf ${CloudInit.SETUP_USER} || true; rm -f /etc/sudoers.d/90-cloud-init-users'
        """.trimIndent()
    }
}
