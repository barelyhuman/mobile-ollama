package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.bootstrap.ExecResult
import com.barelyhuman.mobileollama.bootstrap.HostKey
import com.barelyhuman.mobileollama.bootstrap.HostKeyCheck
import com.barelyhuman.mobileollama.bootstrap.RemoteShell
import com.barelyhuman.mobileollama.bootstrap.RunnerInstall
import com.barelyhuman.mobileollama.bootstrap.SshAuth
import com.barelyhuman.mobileollama.bootstrap.SshException
import com.barelyhuman.mobileollama.bootstrap.SshKeyMaterial
import com.barelyhuman.mobileollama.bootstrap.SshTarget
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private class FakeApi : DigitalOceanApi {
    class Created(val name: String, val region: String, val size: String, val image: String, val userData: String)

    var created: Created? = null
    var polls = 0
    var activeAfterPolls = 2
    var createError: DigitalOceanException? = null
    var pollError: DigitalOceanException? = null
    var deleteError: Exception? = null
    var neverActive = false
    val deleted = mutableListOf<Long>()

    override suspend fun regions() = emptyList<DoRegion>()
    override suspend fun sizes() = emptyList<DoSize>()
    override suspend fun createDroplet(name: String, region: String, size: String, image: String, userData: String): DoDroplet {
        createError?.let { throw it }
        created = Created(name, region, size, image, userData)
        return DoDroplet(42, name, "new", null)
    }
    override suspend fun droplet(id: Long): DoDroplet {
        pollError?.let { throw it }
        polls++
        return if (!neverActive && polls > activeAfterPolls) DoDroplet(id, "box", "active", "203.0.113.50") else DoDroplet(id, "box", "new", null)
    }
    override suspend fun deleteDroplet(id: Long) {
        deleted += id
        deleteError?.let { throw it }
    }
}

/** Answers like a fresh Ubuntu droplet logged into as a sudo user, and records what was asked. */
private class FakeMachine(var probe: String = "os=Ubuntu 24.04\nuid=1000\nuser=setup\napt=1\nsystemd=1\nsudo=1\n") : RemoteShell {
    class Exec(val script: String, val root: Boolean)
    val execs = mutableListOf<Exec>()
    var closed = false
    override fun exec(script: String, root: Boolean, timeoutSeconds: Int): ExecResult {
        execs += Exec(script, root)
        return ExecResult(0, when {
            script.contains("echo \"uid=") -> probe
            script.contains("openssl req") -> "fingerprint=sha256 Fingerprint=" + "CD:".repeat(31) + "CD\n"
            script.contains("systemctl restart") -> "version=1\n"
            else -> ""
        })
    }
    override fun upload(content: ByteArray, remotePath: String, mode: String) = Unit
    override fun close() { closed = true }
}

class DropletSetupTest {
    private val login = SshKeyMaterial.generate(2048)
    private val host = SshKeyMaterial.generate(2048)
    private val spec = DropletSpec("my-box", "nyc3", "s-1vcpu-2gb")

    private val api = FakeApi()
    private val machine = FakeMachine()
    private var clock = 0L
    private val napped = mutableListOf<Long>()

    /** What the machine's sshd presents; set to another key to simulate a stranger answering. */
    private var presentedHostKey: SshKeyMaterial = host
    private var failConnectionsBefore = 0
    private var attempts = 0
    private val targets = mutableListOf<SshTarget>()
    private var lastAuth: SshAuth? = null

    private val undeleted = mutableListOf<Long>()

    private fun setup(install: RunnerInstall = RunnerInstall(), timeouts: SetupTimeouts = SetupTimeouts()): DropletSetup {
        val keys = ArrayDeque(listOf(login, host))
        return DropletSetup(
            api, "dist".toByteArray(),
            connect = { target, auth, check ->
                attempts++
                targets += target; lastAuth = auth
                if (attempts <= failConnectionsBefore) throw SshException("Could not connect to ${target.host}:22 (Connection refused)")
                if (!check.trust(target.host, HostKey("rsa-sha2-512", presentedHostKey.fingerprint))) throw SshException("Setup stopped: the server's host key was not trusted.")
                machine
            },
            install = install, timeouts = timeouts,
            newKey = { keys.removeFirst() },
            sleep = { clock += it; napped += it; yield() }, // a real sleep suspends, which is what lets cancellation get in
            now = { clock },
            onUndeleted = { undeleted += it },
        )
    }

    private fun run(setup: DropletSetup = setup(), progress: (String) -> Unit = {}) = runBlocking { setup.create(spec, progress) }

    private fun failure(setup: DropletSetup = setup()): DropletSetupException {
        try { run(setup); fail("expected setup to fail") } catch (e: DropletSetupException) { return e }
        throw AssertionError()
    }

    @Test fun `a new machine becomes a workspace and the droplet is kept`() {
        val progress = mutableListOf<String>()
        val r = run(progress = { progress += it })
        assertEquals(42, r.dropletId)
        assertEquals("203.0.113.50", r.address)
        assertEquals("https://203.0.113.50:8443", r.runner.url)
        assertTrue(r.runner.token.length == 64)
        assertEquals("cd".repeat(32), r.runner.certSha256)
        assertTrue("a good setup must not delete the machine", api.deleted.isEmpty())
        assertTrue(machine.closed)
        assertEquals(
            listOf(
                "Generating one-time keys", "Creating the machine at DigitalOcean", "Machine created (droplet 42); waiting for it to start",
                "It is running at 203.0.113.50; waiting for it to accept connections", "Checking the machine",
            ),
            progress.take(5),
        )
        assertEquals("Turning SSH off", progress.last())
    }

    @Test fun `the droplet is created with our keys and the right size, region and image`() {
        run()
        val c = api.created!!
        assertEquals(listOf("my-box", "nyc3", "s-1vcpu-2gb", "ubuntu-24-04-x64"), listOf(c.name, c.region, c.size, c.image))
        assertTrue(c.userData.contains(login.publicKeyLine("mobile-ollama-setup")))
        assertTrue(c.userData.contains(host.publicKeyLine("mobile-ollama-host")))
        assertFalse("the login key's private half never leaves the phone", c.userData.contains(login.privateKeyPem().lines()[1]))
    }

    @Test fun `it logs in as the setup user with our key, only to the host key it chose`() {
        run()
        assertEquals(SshTarget("203.0.113.50", 22, "setup"), targets.single())
        assertTrue(lastAuth is SshAuth.Generated)
        assertEquals(login.keyPair, (lastAuth as SshAuth.Generated).keyPair)
    }

    @Test fun `it waits for the droplet to be active`() {
        api.activeAfterPolls = 3
        run()
        assertEquals(4, api.polls)
        assertEquals(listOf(4_000L, 4_000L, 4_000L), napped.take(3))
    }

    @Test fun `ssh is retried while the machine finishes booting`() {
        failConnectionsBefore = 3
        run()
        assertEquals(4, attempts)
    }

    @Test fun `login problems are reported once per reason, so the log shows why it is waiting`() {
        failConnectionsBefore = 4
        val progress = mutableListOf<String>()
        run(progress = { progress += it })
        val notReady = progress.filter { it.startsWith("Not ready yet:") }
        assertEquals("the same reason is not repeated", 1, notReady.size)
        assertTrue(notReady.single(), notReady.single().contains("Connection refused"))
    }

    @Test fun `a stranger's host key shows up in the log as the reason`() {
        presentedHostKey = SshKeyMaterial.generate(2048)
        val progress = mutableListOf<String>()
        try { run(progress = { progress += it }); fail() } catch (_: DropletSetupException) {}
        assertTrue(progress.any { it.startsWith("Not ready yet:") && it.contains("host key was not trusted") })
    }

    @Test fun `once the runner is installed the one-time login is removed and ssh is turned off`() {
        run()
        val last = machine.execs.last()
        assertTrue(last.root)
        assertTrue(last.script.contains("rm -f /home/setup/.ssh/authorized_keys"))
        assertTrue(last.script.contains("systemctl disable --now ssh.socket ssh.service"))
        assertTrue(last.script.contains("userdel -rf setup"))
        // the runner was installed before ssh was turned off, and everything after the probe used sudo
        assertTrue(machine.execs.indexOfFirst { it.script.contains("systemctl restart") } < machine.execs.lastIndex)
        assertTrue(machine.execs.drop(1).all { it.root })
    }

    @Test fun `a stranger answering with a different host key is never trusted and the machine is deleted`() {
        presentedHostKey = SshKeyMaterial.generate(2048)
        val e = failure()
        assertTrue(e.message!!, e.message!!.contains("Could not log in to the new machine"))
        assertTrue(e.message!!, e.message!!.contains("host key was not trusted"))
        assertTrue("nothing was run on it", machine.execs.isEmpty())
        assertEquals(listOf(42L), api.deleted)
        assertTrue(e.message!!.contains("deleted again"))
    }

    @Test fun `a droplet that never starts is deleted`() {
        api.neverActive = true
        val e = failure()
        assertTrue(e.message!!, e.message!!.contains("did not start within 5 minutes"))
        assertEquals(listOf(42L), api.deleted)
        assertTrue(clock >= 5 * 60_000)
    }

    @Test fun `a missing permission fails at once instead of waiting`() {
        api.pollError = DigitalOceanException("That token is not allowed to do this.", 403)
        val e = failure()
        assertTrue(e.message!!, e.message!!.startsWith("That token is not allowed"))
        assertTrue("no pointless waiting", clock < 10_000)
        assertEquals(listOf(42L), api.deleted)
    }

    @Test fun `if creating fails there is nothing to delete`() {
        api.createError = DigitalOceanException("You have reached the limit on the number of Droplets", 422)
        val e = failure()
        assertEquals("You have reached the limit on the number of Droplets", e.message)
        assertTrue(api.deleted.isEmpty())
    }

    @Test fun `a machine that cannot be set up is deleted and the reason is given`() {
        machine.probe = "os=Alpine\nuid=1000\nuser=setup\napt=0\nsystemd=0\nsudo=1\n"
        val e = failure()
        assertTrue(e.message!!, e.message!!.contains("Debian or Ubuntu with systemd"))
        assertEquals(listOf(42L), api.deleted)
        assertTrue(machine.closed)
    }

    @Test fun `if the machine cannot be deleted either, the droplet id is in the message`() {
        machine.probe = "os=Alpine\nuid=1000\nuser=setup\napt=0\nsystemd=0\nsudo=1\n"
        api.deleteError = DigitalOceanException("That token is not allowed to do this.", 403)
        val e = failure()
        assertTrue(e.message!!, e.message!!.contains("Delete droplet 42 in the DigitalOcean dashboard"))
    }

    @Test fun `cancelling deletes the machine`() = runBlocking {
        api.neverActive = true
        val job = launch { runCatching { setup(timeouts = SetupTimeouts(startMs = Long.MAX_VALUE / 4)).create(spec) } }
        repeat(5) { yield() } // let it create the droplet and start polling
        assertTrue("it had started", api.polls > 0)
        job.cancelAndJoin()
        assertEquals(listOf(42L), api.deleted)
    }

    @Test fun `cancelling reports in the log what became of the machine, including when it could not be deleted`() = runBlocking {
        api.neverActive = true
        api.deleteError = DigitalOceanException("That token is not allowed to do this.", 403)
        val log = mutableListOf<String>()
        val job = launch { runCatching { setup(timeouts = SetupTimeouts(startMs = Long.MAX_VALUE / 4)).create(spec) { log += it } } }
        repeat(5) { yield() }
        job.cancelAndJoin()
        assertEquals(listOf(42L), api.deleted)
        assertTrue(log.toString(), log.any { it.contains("Delete droplet 42 in the DigitalOcean dashboard") })
    }

    @Test fun `the original error is kept as the cause so a log shows where it came from`() {
        machine.probe = "os=Alpine\nuid=1000\nuser=setup\napt=0\nsystemd=0\nsudo=1\n"
        val e = failure()
        assertTrue(e.cause is com.barelyhuman.mobileollama.bootstrap.BootstrapException)
        assertTrue(e.cause!!.message!!.contains("Debian or Ubuntu"))
    }

    @Test fun `a custom runner port is used`() {
        val r = run(setup(RunnerInstall(port = 9443)))
        assertEquals("https://203.0.113.50:9443", r.runner.url)
    }

    @Test fun `messages never contain key material`() {
        val progress = mutableListOf<String>()
        run(progress = { progress += it })
        val text = progress.joinToString("\n")
        assertFalse(text.contains("PRIVATE KEY"))
        assertFalse(text.contains(login.publicKeyLine().substringAfter(' ')))
    }

    @Test fun `a delete that fails once is retried and the machine does not stay`() {
        api.neverActive = true
        var failures = 1
        val flaky = object : DigitalOceanApi by api {
            override suspend fun deleteDroplet(id: Long) { if (failures-- > 0) throw DigitalOceanException("timeout", 0) else api.deleteDroplet(id) }
        }
        val s = DropletSetup(flaky, "d".toByteArray(), connect = { _, _, _ -> machine }, timeouts = SetupTimeouts(startMs = 1_000, pollMs = 500), newKey = { login }, sleep = { clock += it; yield() }, now = { clock }, onUndeleted = { undeleted += it })
        try { run(s); fail("expected failure") } catch (e: DropletSetupException) { assertTrue(e.message!!.contains("deleted again")) }
        assertEquals(listOf(42L), api.deleted)
        assertTrue(undeleted.isEmpty())
    }

    @Test fun `a machine that can never be deleted is reported so the app can keep trying`() {
        api.neverActive = true
        api.deleteError = DigitalOceanException("network down", 0)
        val e = failure(setup(timeouts = SetupTimeouts(startMs = 1_000, pollMs = 500)))
        assertEquals(listOf(42L), undeleted)
        assertTrue(e.message!!, e.message!!.contains("network down") && e.message!!.contains("droplet 42"))
        assertEquals(4, api.deleted.size)
    }
}
