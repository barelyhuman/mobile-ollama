package com.barelyhuman.mobileollama.bootstrap

import org.junit.Assume.assumeTrue
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/** A real sshd on a random local port, run as the current user. Tests are skipped where sshd is not installed. */
class TestSshd private constructor(val port: Int, private val process: Process) : AutoCloseable {
    override fun close() { process.destroyForcibly() }

    companion object {
        val user: String = System.getProperty("user.name")

        fun run(vararg cmd: String): String = ProcessBuilder(*cmd).redirectErrorStream(true).start().let { p ->
            p.inputStream.readBytes().decodeToString().also { check(p.waitFor() == 0) { "${cmd.toList()} failed: $it" } }
        }

        fun start(dir: File, hostKey: File, authorizedKeys: String): TestSshd {
            val sshd = listOf("/usr/sbin/sshd", "/usr/bin/sshd").firstOrNull { File(it).canExecute() }
            assumeTrue("sshd is not installed", sshd != null && File("/usr/bin/ssh-keygen").canExecute())
            Files.setPosixFilePermissions(dir.toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))
            Files.setPosixFilePermissions(hostKey.toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
            File(dir, "authorized_keys").writeText(authorizedKeys)
            val port = ServerSocket(0).use { it.localPort }
            if (user == "root") File("/run/sshd").mkdirs()
            File(dir, "sshd_config").writeText(
                """
                Port $port
                ListenAddress 127.0.0.1
                HostKey ${hostKey.path}
                PidFile ${File(dir, "sshd.pid").path}
                AuthorizedKeysFile ${File(dir, "authorized_keys").path}
                PubkeyAuthentication yes
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                UsePAM no
                StrictModes no
                PermitRootLogin yes
                LogLevel ERROR
                """.trimIndent(),
            )
            val process = ProcessBuilder(sshd!!, "-D", "-e", "-f", File(dir, "sshd_config").path).redirectErrorStream(true).start()
            repeat(50) {
                if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return TestSshd(port, process)
                Thread.sleep(100)
            }
            process.destroyForcibly()
            error("sshd did not start")
        }
    }
}
