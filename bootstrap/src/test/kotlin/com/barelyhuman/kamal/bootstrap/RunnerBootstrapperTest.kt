package com.barelyhuman.kamal.bootstrap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A machine that answers the way a real Ubuntu box would, and records everything it was asked to do. */
private class FakeMachine(
    var probe: String = "os=Ubuntu 24.04 LTS\nuid=0\nuser=root\napt=1\nsystemd=1\nsudo=0\n",
    var failOn: String? = null,
    var failOutput: String = "boom",
    val fingerprint: String = "AB:CD:" + "12:".repeat(29) + "EF" // 32 bytes, like a real SHA-256,
) : RemoteShell {
    class Exec(val script: String, val root: Boolean)
    class Upload(val path: String, val content: String, val mode: String)

    val execs = mutableListOf<Exec>()
    val uploads = mutableListOf<Upload>()

    override fun exec(script: String, root: Boolean, timeoutSeconds: Int): ExecResult {
        execs += Exec(script, root)
        dropsLeft.entries.firstOrNull { script.contains(it.key) && it.value > 0 }?.let { it.setValue(it.value - 1); throw SshLostException("the connection closed before the step finished") }
        failOn?.let { if (script.contains(it)) return ExecResult(1, failOutput) }
        return ExecResult(
            0,
            when {
                script.contains("echo \"uid=") -> probe
                script.contains("openssl req") -> "some noise\nfingerprint=sha256 Fingerprint=$fingerprint\n"
                script.contains("systemctl restart") -> "version=1\n"
                else -> ""
            },
        )
    }

    override fun upload(content: ByteArray, remotePath: String, mode: String) {
        uploads += Upload(remotePath, content.decodeToString(), mode)
    }

    /** Steps (by substring) that lose the connection this many times before working. */
    val dropsLeft = mutableMapOf<String, Int>()
    var reconnects = 0
    override fun reconnect() { reconnects++ }

    override fun close() = Unit
}

class RunnerBootstrapperTest {
    private val dist = "fake-tarball".toByteArray()

    @Test fun `a fresh ubuntu box is set up and the result carries what the app needs`() {
        val m = FakeMachine()
        val progress = mutableListOf<String>()
        val r = RunnerBootstrapper(dist).run(m, "203.0.113.7") { progress += it }

        assertEquals("https://203.0.113.7:8443", r.url)
        assertTrue(r.token, Regex("[0-9a-f]{64}").matches(r.token))
        assertEquals("abcd" + "12".repeat(29) + "ef", r.certSha256)
        assertEquals("1", r.version)
        assertEquals(
            listOf("Checking the machine", "Installing Java, git, Python and build tools (this can take a few minutes)", "Creating the runner user",
                "Uploading the runner", "Creating the access token and certificate", "Starting the runner"),
            progress,
        )
    }

    @Test fun `secrets only travel as uploaded files, never in a command`() {
        val m = FakeMachine()
        val r = RunnerBootstrapper(dist).run(m, "203.0.113.7")
        val env = m.uploads.single { it.path.endsWith(".env") }
        assertEquals("0600", env.mode)
        assertTrue(env.content.contains("RUNNER_TOKEN=${r.token}"))
        val password = Regex("RUNNER_TLS_PASSWORD=([0-9a-f]+)").find(env.content)!!.groupValues[1]
        assertEquals(48, password.length)
        for (e in m.execs) {
            assertFalse("token leaked into a command", e.script.contains(r.token))
            assertFalse("keystore password leaked into a command", e.script.contains(password))
        }
        assertTrue("password must be read from the environment, not passed as an argument", m.execs.any { it.script.contains("-passout env:RUNNER_TLS_PASSWORD") })
    }

    @Test fun `every run makes a new token`() {
        val a = RunnerBootstrapper(dist).run(FakeMachine(), "h.example")
        val b = RunnerBootstrapper(dist).run(FakeMachine(), "h.example")
        assertTrue(a.token != b.token)
    }

    @Test fun `the runner is uploaded and runs as an unprivileged hardened service`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "h.example")
        assertEquals("fake-tarball", m.uploads.single { it.path.endsWith(".tar.gz") }.content)
        val unit = m.uploads.single { it.path.endsWith(".service") }.content
        for (line in listOf("User=kamal-runner", "NoNewPrivileges=true", "ProtectSystem=strict", "ProtectHome=true", "PrivateTmp=true",
            "ReadWritePaths=/var/lib/kamal-runner", "RUNNER_PORT=8443", "RUNNER_TLS_KEYSTORE=/etc/kamal-runner/runner.p12")) {
            assertTrue("missing $line in\n$unit", unit.contains(line))
        }
        assertFalse(unit.contains("User=root"))
    }

    @Test fun `as root no sudo is used, as a normal user every setup step uses sudo`() {
        val root = FakeMachine()
        RunnerBootstrapper(dist).run(root, "h.example")
        assertTrue(root.execs.none { it.root })

        val user = FakeMachine(probe = "os=Ubuntu 22.04\nuid=1000\nuser=ubuntu\napt=1\nsystemd=1\nsudo=1\n")
        RunnerBootstrapper(dist).run(user, "h.example")
        // the first call only inspects the machine; everything after changes it
        assertFalse(user.execs.first().root)
        assertTrue(user.execs.drop(1).all { it.root })
    }

    @Test fun `setup retires a runner installed under the old mobile-ollama name and keeps its workspaces`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "203.0.113.7")
        val script = m.execs.map { it.script }.first { "mobile-ollama-runner.service" in it && "useradd" in it }
        assertTrue(script, "systemctl disable --now mobile-ollama-runner.service" in script)
        assertTrue(script, "mv /var/lib/mobile-ollama-runner /var/lib/kamal-runner" in script)
        assertTrue(script, script.indexOf("mv /var/lib/mobile-ollama-runner") < script.indexOf("useradd"))
        assertTrue(script, "chown -R kamal-runner:kamal-runner /var/lib/kamal-runner" in script)
    }

    @Test fun `every setup script is valid bash`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "203.0.113.7")
        for (e in m.execs) {
            val p = ProcessBuilder("bash", "-n").redirectErrorStream(true).start()
            p.outputStream.use { it.write(e.script.toByteArray()) }
            val out = p.inputStream.readBytes().decodeToString()
            assertEquals("bash -n failed for:\n${e.script}\n$out", 0, p.waitFor())
        }
    }

    @Test fun `a user without root or sudo is told what to do`() {
        val m = FakeMachine(probe = "os=Ubuntu\nuid=1000\nuser=bob\napt=1\nsystemd=1\nsudo=0\n")
        try { RunnerBootstrapper(dist).run(m, "h"); fail() } catch (e: BootstrapException) {
            assertTrue(e.message, e.message!!.contains("root") && e.message!!.contains("passwordless sudo") && e.message!!.contains("bob"))
        }
        assertEquals("nothing was changed", 1, m.execs.size)
    }

    @Test fun `unsupported systems are refused before anything changes`() {
        for (probe in listOf("os=Alpine Linux\nuid=0\nuser=root\napt=0\nsystemd=0\nsudo=0\n", "os=Debian\nuid=0\nuser=root\napt=1\nsystemd=0\nsudo=0\n")) {
            val m = FakeMachine(probe = probe)
            try { RunnerBootstrapper(dist).run(m, "h"); fail() } catch (e: BootstrapException) {
                assertTrue(e.message, e.message!!.contains("Debian or Ubuntu with systemd"))
            }
            assertEquals(1, m.execs.size)
            assertTrue(m.uploads.isEmpty())
        }
    }

    @Test fun `a failing step reports what failed and the end of its output`() {
        val m = FakeMachine(failOn = "--fix-missing", failOutput = (1..30).joinToString("\n") { "line $it" })
        try { RunnerBootstrapper(dist).run(m, "h"); fail() } catch (e: BootstrapException) {
            assertTrue(e.message, e.message!!.startsWith("Could not install packages (exit 1)."))
            assertTrue(e.message!!.contains("line 30") && !e.message!!.contains("line 5\n"))
        }
        assertTrue("nothing was uploaded after the failure", m.uploads.isEmpty())
    }

    @Test fun `an unreadable fingerprint is an error, not a silent weak pin`() {
        val m = object : RemoteShell by FakeMachine() {
            override fun exec(script: String, root: Boolean, timeoutSeconds: Int) =
                if (script.contains("openssl req")) ExecResult(0, "fingerprint=garbage") else FakeMachine().exec(script, root, timeoutSeconds)
        }
        try { RunnerBootstrapper(dist).run(m, "h"); fail() } catch (e: BootstrapException) {
            assertTrue(e.message, e.message!!.contains("fingerprint"))
        }
    }

    @Test fun `hosts are validated so they cannot inject into scripts`() {
        for (bad in listOf("a; rm -rf /", "x\$(id)", "host name", "", "a'b")) {
            try { RunnerBootstrapper(dist).run(FakeMachine(), bad); fail("accepted '$bad'") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun `ipv6 hosts get brackets and an IP certificate name`() {
        val m = FakeMachine()
        val r = RunnerBootstrapper(dist).run(m, "2001:db8::1")
        assertEquals("https://[2001:db8::1]:8443", r.url)
        assertTrue(m.execs.any { it.script.contains("subjectAltName=IP:2001:db8::1") })
        val dns = FakeMachine()
        RunnerBootstrapper(dist).run(dns, "box.example.com")
        assertTrue(dns.execs.any { it.script.contains("subjectAltName=DNS:box.example.com") })
    }

    @Test fun `a custom public host and port are used`() {
        val r = RunnerBootstrapper(dist, RunnerInstall(port = 9443, publicHost = "public.example.com")).run(FakeMachine(), "10.0.0.5")
        assertEquals("https://public.example.com:9443", r.url)
    }

    @Test fun `low ports are refused`() {
        try { RunnerBootstrapper(dist, RunnerInstall(port = 22)).run(FakeMachine(), "h"); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun `package installation waits for the dpkg lock and retries transient failures`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "h.example")
        val install = m.execs.single { it.script.contains("DPkg::Lock::Timeout") }.script
        assertTrue(install, install.contains("DPkg::Lock::Timeout=300") && install.contains("Acquire::Retries=5") && install.contains("for attempt in 1 2 3"))
        assertTrue(install.contains("openjdk-17-jre-headless") && install.contains("git") && install.contains("python3"))
    }

    @Test fun `the runner archive is unpacked whether or not it is compressed`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "h.example")
        val unpack = m.execs.single { it.script.contains("--strip-components=1") }.script
        assertTrue(unpack, unpack.contains("tar xf ") && !unpack.contains("tar xzf"))
    }

    @Test fun `a connection lost during the long install is re-opened and the step repeated`() {
        val m = FakeMachine().apply { dropsLeft["DPkg::Lock"] = 1 }
        val progress = mutableListOf<String>()
        val r = RunnerBootstrapper(dist, pause = {}).run(m, "203.0.113.7") { progress += it }
        assertEquals("1", r.version)
        assertEquals(1, m.reconnects)
        assertEquals(2, m.execs.count { it.script.contains("DPkg::Lock") })
        assertTrue(progress.any { it.startsWith("Connection lost during \"install packages\"") })
    }

    @Test fun `a connection that keeps dropping gives up with a clear message`() {
        val m = FakeMachine().apply { dropsLeft["DPkg::Lock"] = 99 }
        try { RunnerBootstrapper(dist, pause = {}).run(m, "203.0.113.7"); fail("expected failure") } catch (e: BootstrapException) {
            assertTrue(e.message, e.message!!.contains("Lost the connection while trying to install packages"))
        }
        assertEquals(3, m.reconnects)
    }

    @Test fun `the install first heals a half-finished package install`() {
        val m = FakeMachine()
        RunnerBootstrapper(dist).run(m, "203.0.113.7")
        assertTrue(m.execs.first { it.script.contains("DPkg::Lock") }.script.contains("dpkg --configure -a"))
    }
}
