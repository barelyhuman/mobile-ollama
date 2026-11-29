package com.barelyhuman.mobileollama.bootstrap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SshKeyMaterialTest {
    @get:Rule val tmp = TemporaryFolder()

    // 2048 bits keeps the tests quick; the app uses 3072.
    private val key = SshKeyMaterial.generate(2048)

    private fun keygen() = assumeTrue("ssh-keygen is not installed", File("/usr/bin/ssh-keygen").canExecute())

    private fun privateFile(): File = tmp.newFile("key").also {
        it.writeText(key.privateKeyPem())
        it.setReadable(false, false); it.setReadable(true, true); it.setWritable(true, true)
    }

    @Test fun `the private key is a PEM that openssh reads, and its public half matches ours`() {
        keygen()
        val derived = TestSshd.run("ssh-keygen", "-y", "-f", privateFile().path).trim()
        assertEquals(key.publicKeyLine(), derived.split(" ").take(2).joinToString(" "))
    }

    @Test fun `the fingerprint matches what ssh-keygen reports`() {
        keygen()
        val pubFile = tmp.newFile("key.pub").also { it.writeText(key.publicKeyLine("test") + "\n") }
        assertEquals(key.fingerprint, TestSshd.run("ssh-keygen", "-lf", pubFile.path).split(" ")[1])
    }

    @Test fun `the pem has the traditional rsa header and 64 column lines`() {
        val pem = key.privateKeyPem()
        assertTrue(pem.startsWith("-----BEGIN RSA PRIVATE KEY-----\n") && pem.endsWith("-----END RSA PRIVATE KEY-----\n"))
        assertTrue(pem.lines().filter { !it.startsWith("-----") && it.isNotEmpty() }.all { it.length <= 64 })
    }

    @Test fun `public key lines include the comment only when asked`() {
        assertEquals(2, key.publicKeyLine().split(" ").size)
        assertTrue(key.publicKeyLine("mobile-ollama setup").endsWith(" mobile-ollama setup"))
    }

    @Test fun `printing never reveals the private key`() {
        val text = key.toString()
        assertTrue(text, text.startsWith("SshKeyMaterial(SHA256:"))
        assertFalse(text.contains("PRIVATE"))
        assertEquals("Generated(key)", SshAuth.Generated(key.keyPair).toString())
    }

    @Test fun `keys are different every time`() {
        assertTrue(key.fingerprint != SshKeyMaterial.generate(2048).fingerprint)
    }

    @Test fun `a server using our host key is recognised, and our login key works`() {
        val dir = tmp.newFolder("sshd")
        val host = SshKeyMaterial.generate(2048)
        val login = SshKeyMaterial.generate(2048)
        val hostFile = File(dir, "host").also { it.writeText(host.privateKeyPem()) }
        TestSshd.start(dir, hostFile, login.publicKeyLine("login") + "\n").use { sshd ->
            var seen: HostKey? = null
            SshShell.connect(SshTarget("127.0.0.1", sshd.port, TestSshd.user), SshAuth.Generated(login.keyPair), { _, k -> seen = k; true }).use {
                assertEquals("done", it.exec("echo done").output.trim())
            }
            assertEquals(host.fingerprint, seen!!.sha256)
            assertTrue(seen!!.algorithm, seen!!.algorithm in setOf("ssh-rsa", "rsa-sha2-256", "rsa-sha2-512")) // modern OpenSSH signs RSA keys with SHA-2
        }
    }

    @Test fun `a login key the server does not know is refused`() {
        val dir = tmp.newFolder("sshd2")
        val host = SshKeyMaterial.generate(2048)
        val hostFile = File(dir, "host").also { it.writeText(host.privateKeyPem()) }
        TestSshd.start(dir, hostFile, SshKeyMaterial.generate(2048).publicKeyLine() + "\n").use { sshd ->
            try {
                SshShell.connect(SshTarget("127.0.0.1", sshd.port, TestSshd.user), SshAuth.Generated(key.keyPair), { _, _ -> true }); org.junit.Assert.fail()
            } catch (e: SshException) {
                assertTrue(e.message, e.message!!.contains("did not accept those credentials"))
            }
        }
    }
}
