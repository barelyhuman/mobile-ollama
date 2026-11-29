package com.barelyhuman.mobileollama.bootstrap

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/** Runs against a real sshd started just for the test (unprivileged, on a random local port). Skipped where sshd is not installed. */
class SshShellTest {
    @get:Rule val tmp = TemporaryFolder()

    private var sshd: Process? = null
    private var port = 0
    private lateinit var dir: File
    private lateinit var hostFingerprint: String
    private val user = System.getProperty("user.name")

    private fun run(vararg cmd: String) = ProcessBuilder(*cmd).redirectErrorStream(true).start().let { p -> p.inputStream.readBytes().decodeToString().also { assertEquals(it, 0, p.waitFor()) } }

    private fun key(name: String, type: String, format: String): String {
        val f = File(dir, name)
        run("ssh-keygen", "-q", "-t", type, "-m", format, "-N", "", "-f", f.path, "-C", name)
        return f.readText()
    }

    @Before fun startSshd() {
        val sshdBinary = listOf("/usr/sbin/sshd", "/usr/bin/sshd").firstOrNull { File(it).canExecute() }
        assumeTrue("sshd is not installed", sshdBinary != null && File("/usr/bin/ssh-keygen").canExecute())
        dir = tmp.newFolder("ssh")
        Files.setPosixFilePermissions(dir.toPath(), setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", File(dir, "hostkey").path)
        hostFingerprint = run("ssh-keygen", "-lf", File(dir, "hostkey.pub").path).split(" ")[1]
        key("id_ed25519", "ed25519", "RFC4716")
        key("id_rsa", "rsa", "PEM")
        File(dir, "authorized_keys").writeText(File(dir, "id_ed25519.pub").readText() + File(dir, "id_rsa.pub").readText())
        port = ServerSocket(0).use { it.localPort }
        File("/run/sshd").takeIf { !it.exists() && System.getProperty("user.name") == "root" }?.mkdirs()
        File(dir, "sshd_config").writeText(
            """
            Port $port
            ListenAddress 127.0.0.1
            HostKey ${File(dir, "hostkey").path}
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
        sshd = ProcessBuilder(sshdBinary!!, "-D", "-e", "-f", File(dir, "sshd_config").path).redirectErrorStream(true).start()
        repeat(50) { if (runCatching { java.net.Socket("127.0.0.1", port).close() }.isSuccess) return; Thread.sleep(100) }
        fail("sshd did not start: ${sshd!!.inputStream.available()}")
    }

    @After fun stopSshd() { sshd?.destroyForcibly() }

    private val trustAll = HostKeyCheck { _, _ -> true }
    private fun connect(keyFile: String = "id_ed25519", check: HostKeyCheck = trustAll) =
        SshShell.connect(SshTarget("127.0.0.1", port, user), SshAuth.Key(File(dir, keyFile).readText()), check)

    @Test fun `connects with an openssh ed25519 key and reports the host key fingerprint`() {
        var seen: HostKey? = null
        connect(check = { _, k -> seen = k; true }).use { }
        assertEquals(hostFingerprint, seen!!.sha256)
        assertEquals("ssh-ed25519", seen!!.algorithm)
    }

    @Test fun `connects with a classic pem rsa key`() {
        connect("id_rsa").use { assertEquals("ok", it.exec("echo ok").output.trim()) }
    }

    @Test fun `exec returns the exit code and merges stderr`() {
        connect().use {
            val r = it.exec("echo out; echo err 1>&2; exit 3")
            assertEquals(3, r.exitCode)
            assertEquals(setOf("out", "err"), r.output.lines().filter { l -> l.isNotBlank() }.toSet())
        }
    }

    @Test fun `scripts with quotes and heredocs run exactly as written`() {
        connect().use {
            val script = "cat <<'EOF'\nit's \"quoted\" \$HOME `not run`\nEOF\nprintf '%s\\n' \"\$((6*7))\""
            assertEquals("it's \"quoted\" \$HOME `not run`\n42", it.exec(script).output.trim())
        }
    }

    @Test fun `upload writes the bytes with the requested mode`() {
        val target = File(tmp.root, "uploaded.bin")
        val bytes = ByteArray(6_000_000) { (it % 251).toByte() }
        connect().use { it.upload(bytes, target.path, "0600") }
        assertTrue(bytes.contentEquals(target.readBytes()))
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(target.toPath()))
    }

    @Test fun `a rejected host key stops the connection`() {
        try { connect(check = { _, _ -> false }); fail() } catch (e: SshException) {
            assertTrue(e.message, e.message!!.contains("host key was not trusted"))
        }
    }

    @Test fun `the wrong key is reported as bad credentials`() {
        val other = File(dir, "other")
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", other.path)
        try {
            SshShell.connect(SshTarget("127.0.0.1", port, user), SshAuth.Key(other.readText()), trustAll); fail()
        } catch (e: SshException) {
            assertTrue(e.message, e.message!!.contains("did not accept those credentials"))
        }
    }

    @Test fun `nothing listening is a readable error`() {
        val closed = ServerSocket(0).use { it.localPort }
        try { SshShell.connect(SshTarget("127.0.0.1", closed, user), SshAuth.Password("x"), trustAll, timeoutMs = 3_000); fail() } catch (e: SshException) {
            assertTrue(e.message, e.message!!.startsWith("Could not connect to 127.0.0.1:$closed"))
        }
    }

    @Test fun `a step that hangs is cut off`() {
        connect().use {
            val started = System.nanoTime()
            try { it.exec("sleep 20", timeoutSeconds = 1); fail() } catch (e: SshException) {
                assertTrue(e.message, e.message!!.contains("longer than 1 seconds"))
            }
            assertTrue((System.nanoTime() - started) < 8_000_000_000)
        }
    }

    @Test fun `host key fingerprints use the openssh format`() {
        val fp = SshShell.fingerprint(ByteArray(32) { it.toByte() })
        assertTrue(fp, Regex("SHA256:[A-Za-z0-9+/]{43}").matches(fp))
        assertFalse(fp.endsWith("="))
    }
}
