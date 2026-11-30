package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.agent.ArgsResult
import com.barelyhuman.mobileollama.agent.RemoteToolbox
import com.barelyhuman.mobileollama.agent.validateArgs
import com.barelyhuman.mobileollama.bootstrap.SshShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Creates a REAL droplet in a real DigitalOcean account (about 2 cents an hour), sets it up exactly as the app
 * does, uses it, and deletes it again. Skipped unless DO_LIVE_TOKEN is set, so it never runs by accident.
 * The droplet is deleted whether the test passes or fails, and its name starts with `mobile-ollama-live-`
 * so a leftover is easy to spot.
 */
class DigitalOceanLiveTest {
    private val token: String? = System.getenv("DO_LIVE_TOKEN")
    private val t0 = System.nanoTime()
    private fun say(msg: String) = println("live [%5.1fs] %s".format((System.nanoTime() - t0) / 1e9, msg))

    private suspend fun run(box: RemoteToolbox, command: String): String {
        val tool = box.tools().first { it.name == "run_command" }
        val ok = validateArgs(tool, buildJsonObject { put("command", command) }) as ArgsResult.Ok
        return tool.execute(ok.args).output
    }

    private fun portOpen(host: String, port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 4_000) } }.isSuccess

    @Test fun `a real droplet becomes a working workspace and is deleted afterwards`() = runBlocking {
        assumeTrue("set DO_LIVE_TOKEN to run this against a real account", token != null)
        val api = DigitalOceanClient(token!!)

        say("missing permissions: ${api.missingPermissions().ifEmpty { listOf("none") }}")
        val regions = api.regions().filter { it.available }
        val sizes = api.sizes()
        val region = listOf("nyc3", "sfo3", "ams3", "fra1", "lon1", "tor1", "sgp1").firstOrNull { r -> regions.any { it.slug == r } && suggestedSizes(sizes, r).isNotEmpty() }
            ?: regions.first { suggestedSizes(sizes, it.slug).isNotEmpty() }.slug
        val size = suggestedSizes(sizes, region).first()
        say("using region $region, size ${size.slug} (${size.label}), ${"$%.4f".format(size.hourlyUsd)}/hour")

        var droplet: Long? = null
        try {
            val spec = DropletSpec("mobile-ollama-live-${System.currentTimeMillis() / 1000}", region, size.slug)
            val result = DropletSetup(api, File(System.getProperty("runner.dist")).readBytes(), { target, auth, check -> SshShell.connect(target, auth, check) })
                .create(spec) { say(it) }
            droplet = result.dropletId
            say("setup finished: ${result.runner.url} (droplet ${result.dropletId})")

            // use it exactly as the app does
            val box = RemoteToolbox(result.runner.url, result.runner.token, "live", result.runner.certSha256)
            assertEquals(6, box.check())
            say("runner reachable with the pinned certificate")
            assertEquals("hi\n[exit code 0]", run(box, "echo hi"))
            val tools = run(box, "python3 --version && git --version && java -version 2>&1 | head -1")
            say("tools: " + tools.replace("\n", " | "))
            assertTrue(tools, tools.contains("Python 3") && tools.contains("git version"))
            assertEquals("mobile-runner\n[exit code 0]", run(box, "id -un"))

            // SSH was turned off after setup
            var closed = false
            repeat(24) { if (!closed) { closed = !portOpen(result.address, 22); if (!closed) delay(5_000) } }
            say("ssh port closed after setup: $closed")
            assertTrue("sshd should have been turned off", closed)
        } finally {
            droplet?.let {
                say("deleting droplet $it")
                api.deleteDroplet(it)
                say("deleted")
            }
        }
    }
}
