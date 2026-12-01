package com.barelyhuman.mobileollama.bootstrap

import com.trilead.ssh2.ChannelCondition
import com.trilead.ssh2.Connection
import com.trilead.ssh2.InteractiveCallback
import com.trilead.ssh2.ServerHostKeyVerifier
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class SshTarget(val host: String, val port: Int = 22, val user: String)

sealed interface SshAuth {
    data class Password(val password: String) : SshAuth
    data class Key(val privateKeyPem: String, val passphrase: String? = null) : SshAuth

    /** A key the app generated itself (used for machines it creates), so no PEM text is involved. */
    class Generated(val keyPair: java.security.KeyPair) : SshAuth {
        override fun toString() = "Generated(key)"
    }
}

/** Fingerprint in OpenSSH's format ("SHA256:...", base64 without padding), which is what people compare against. */
data class HostKey(val algorithm: String, val sha256: String)

/** Asked once, before anything is sent. Returning false aborts the connection. */
fun interface HostKeyCheck {
    fun trust(host: String, key: HostKey): Boolean
}

open class SshException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The connection broke while a step was running (not that the step failed). Reconnecting and repeating the step can help. */
class SshLostException(message: String, cause: Throwable? = null) : SshException(message, cause)

data class ExecResult(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

/** The only things setup needs from a machine. The real implementation is SSH; tests use a fake. */
interface RemoteShell : AutoCloseable {
    /** Runs [script] with bash (as root through sudo when [root]) and returns exit code and combined output. */
    fun exec(script: String, root: Boolean = false, timeoutSeconds: Int = 600): ExecResult

    /** Opens a new connection after the old one was lost. Not every shell can. */
    fun reconnect() { throw SshException("this connection cannot be re-opened") }

    /** Writes a file as the SSH user. Secrets go through here, never through a command line. */
    fun upload(content: ByteArray, remotePath: String, mode: String = "0644")
}

/**
 * SSH through ConnectBot's sshlib (built for Android). Used only during setup.
 *
 * Long steps (installing packages can be silent for minutes) send a keepalive every [keepAliveSeconds], because home
 * routers and phone networks drop connections that stay quiet, and a dropped connection is reported as
 * [SshLostException] instead of as a result, so the caller can reconnect and try again.
 */
class SshShell private constructor(
    private var connection: Connection,
    private val target: SshTarget,
    private val auth: SshAuth,
    private val hostKeyCheck: HostKeyCheck,
    private val timeoutMs: Int,
    private val keepAliveSeconds: Int,
) : RemoteShell {
    override fun exec(script: String, root: Boolean, timeoutSeconds: Int): ExecResult {
        val session = try { connection.openSession() } catch (e: IOException) { throw SshLostException("lost the connection: ${e.message}", e) }
        try {
            // The script goes in through stdin, so nothing sensitive shows up in a process list and quoting never matters.
            session.execCommand(if (root) "sudo -n bash -s 2>&1" else "bash -s 2>&1")
            session.stdin.use { it.write(script.toByteArray()) }
            // Read output as it arrives: if nobody reads, a chatty command fills the channel window and stalls.
            var output = ByteArray(0)
            val reader = thread(isDaemon = true, name = "ssh-output") { output = runCatching { session.stdout.readBytes() }.getOrDefault(output) }
            val deadline = System.nanoTime() + timeoutSeconds * 1_000_000_000L
            while (true) {
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) throw SshException("a setup step took longer than $timeoutSeconds seconds")
                val status = session.waitForCondition(ChannelCondition.EXIT_STATUS or ChannelCondition.CLOSED, minOf(remainingMs, keepAliveSeconds * 1000L))
                if (status and ChannelCondition.TIMEOUT == 0) break
                try { connection.sendIgnorePacket() } catch (e: IOException) { throw SshLostException("lost the connection: ${e.message}", e) }
            }
            reader.join(5_000)
            // No exit status means the connection closed before the command finished; that is not "exit -1".
            val code = session.exitStatus ?: throw SshLostException("the connection closed before the step finished")
            return ExecResult(code, output.decodeToString())
        } catch (e: IOException) {
            throw SshLostException("lost the connection: ${e.message}", e)
        } finally {
            session.close()
        }
    }

    override fun upload(content: ByteArray, remotePath: String, mode: String) {
        val dir = remotePath.substringBeforeLast('/', ".")
        val name = remotePath.substringAfterLast('/')
        try {
            connection.createSCPClient().put(content, name, dir, mode)
        } catch (e: IOException) {
            throw SshLostException("could not upload $name: ${e.message}", e)
        }
    }

    override fun reconnect() {
        runCatching { connection.close() }
        connection = openConnection(target, auth, hostKeyCheck, timeoutMs)
    }

    override fun close() = connection.close()

    companion object {
        fun connect(target: SshTarget, auth: SshAuth, hostKeyCheck: HostKeyCheck, timeoutMs: Int = 15_000, keepAliveSeconds: Int = 15): SshShell =
            SshShell(openConnection(target, auth, hostKeyCheck, timeoutMs), target, auth, hostKeyCheck, timeoutMs, keepAliveSeconds)

        private fun openConnection(target: SshTarget, auth: SshAuth, hostKeyCheck: HostKeyCheck, timeoutMs: Int): Connection {
            val connection = Connection(target.host, target.port)
            val rejected = AtomicBoolean(false)
            try {
                connection.connect(
                    ServerHostKeyVerifier { host, _, algorithm, key ->
                        val ok = hostKeyCheck.trust(host, HostKey(algorithm, fingerprint(key)))
                        if (!ok) rejected.set(true)
                        ok
                    },
                    timeoutMs, timeoutMs,
                )
                val authenticated = when (auth) {
                    is SshAuth.Password ->
                        connection.authenticateWithPassword(target.user, auth.password) ||
                            // Many servers only offer keyboard-interactive for passwords.
                            (connection.isAuthMethodAvailable(target.user, "keyboard-interactive") &&
                                connection.authenticateWithKeyboardInteractive(target.user, answerWith(auth.password)))
                    is SshAuth.Key ->
                        connection.authenticateWithPublicKey(target.user, auth.privateKeyPem.toCharArray(), auth.passphrase)
                    is SshAuth.Generated -> connection.authenticateWithPublicKey(target.user, auth.keyPair)
                }
                if (!authenticated) throw SshException("The server did not accept those credentials for ${target.user}@${target.host}.")
                return connection
            } catch (e: SshException) {
                connection.close(); throw e
            } catch (e: IOException) {
                connection.close()
                val why = generateSequence<Throwable>(e) { it.cause }.joinToString(": ") { it.message ?: it::class.simpleName.orEmpty() }
                throw SshException(if (rejected.get()) "Setup stopped: the server's host key was not trusted." else "Could not connect to ${target.host}:${target.port} ($why).", e)
            }
        }

        fun fingerprint(hostKey: ByteArray): String =
            "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(hostKey))

        private fun answerWith(password: String) = InteractiveCallback { _, _, numPrompts, _, _ ->
            Array(numPrompts) { password }
        }
    }
}
