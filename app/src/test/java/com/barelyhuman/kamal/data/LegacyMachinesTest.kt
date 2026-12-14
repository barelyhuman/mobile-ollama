package com.barelyhuman.kamal.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyMachinesTest {
    // The shape the old app saved (extra fields included): see RemoteEnvironment in the kamal-legacy tag.
    private val envs = """[
        {"id":"a","name":"kamal","url":"https://139.59.10.63:8443","certSha256":"x","provider":"digitalocean","providerId":"625129746","monthlyUsd":12.0},
        {"id":"b","name":"kamal","url":"","certSha256":"","provider":"boxd","providerId":"87da6161-b3b0-4853-b8a0-1c6f55016b27","region":"fra","workspaceRoot":"/home/boxd/kamal"},
        {"id":"c","name":"my own server","url":"https://example.com:8443","certSha256":"y"}
    ]"""

    @Test fun `machines the old app created are listed, a server the person owns is not`() {
        val lines = LegacyMachines.describe(envs, emptySet(), null)
        assertEquals(
            listOf("DigitalOcean droplet 625129746 (\"kamal\")", "boxd machine \"kamal\" (87da6161-b3b0-4853-b8a0-1c6f55016b27, fra)"),
            lines,
        )
    }

    @Test fun `machines a failed setup could not delete are listed once`() {
        val lines = LegacyMachines.describe(envs, setOf("625129746", "111"), """[{"id":"zzz","region":"nyc"}]""")
        assertEquals(4, lines.size)
        assertTrue(lines.any { it == "DigitalOcean droplet 111 (a failed setup could not delete it)" })
        assertTrue(lines.any { it == "boxd machine zzz (a failed setup could not delete it)" })
        assertEquals(1, lines.count { it.contains("625129746") })
    }

    @Test fun `nothing stored, or unreadable data, gives no lines`() {
        assertTrue(LegacyMachines.describe(null, emptySet(), null).isEmpty())
        assertTrue(LegacyMachines.describe("not json", emptySet(), "{}").isEmpty())
    }
}
