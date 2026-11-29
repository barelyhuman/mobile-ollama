package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.bootstrap.SshKeyMaterial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudInitTest {
    @get:Rule val tmp = TemporaryFolder()

    private val login = SshKeyMaterial.generate(2048)
    private val host = SshKeyMaterial.generate(2048)
    private val userData = CloudInit.userData(login, host)

    @Test fun `it is a cloud-config that installs our host key and only our login key`() {
        assertTrue(userData.startsWith("#cloud-config\n"))
        assertTrue(userData.contains("ssh_genkeytypes: [rsa]"))
        assertTrue(userData.contains(host.publicKeyLine("mobile-ollama-host")))
        assertTrue(userData.contains(login.publicKeyLine("mobile-ollama-setup")))
        assertTrue(userData.contains("name: setup") && userData.contains("lock_passwd: true"))
        assertTrue(userData.contains("PasswordAuthentication no") && userData.contains("PermitRootLogin no"))
    }

    @Test fun `the login key's private half is never in it, the host key's must be`() {
        assertFalse(userData.contains(login.privateKeyPem().lines()[1]))
        assertTrue(userData.contains(host.privateKeyPem().lines()[1]))
    }

    @Test fun `it fits comfortably within the 64 KB limit`() {
        assertTrue(userData.length < 8_000)
    }

    @Test fun `it is valid yaml and every value survives a round trip`() {
        assumeTrue("needs python3 with PyYAML", ProcessBuilder("python3", "-c", "import yaml").start().waitFor() == 0)
        val file = tmp.newFile("user-data.yaml").also { it.writeText(userData) }
        val script = """
            import yaml, json, sys
            d = yaml.safe_load(open(sys.argv[1]))
            print(json.dumps(d))
        """.trimIndent()
        val out = ProcessBuilder("python3", "-c", script, file.path).redirectErrorStream(true).start().let { p -> p.inputStream.readBytes().decodeToString().also { assertEquals(it, 0, p.waitFor()) } }
        val json = kotlinx.serialization.json.Json.parseToJsonElement(out) as kotlinx.serialization.json.JsonObject
        fun str(e: kotlinx.serialization.json.JsonElement?) = (e as kotlinx.serialization.json.JsonPrimitive).content

        val keys = json["ssh_keys"] as kotlinx.serialization.json.JsonObject
        assertEquals(host.privateKeyPem(), str(keys["rsa_private"]))
        assertEquals(host.publicKeyLine("mobile-ollama-host"), str(keys["rsa_public"]))
        val user = (json["users"] as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject
        assertEquals("setup", str(user["name"]))
        assertEquals(login.publicKeyLine("mobile-ollama-setup"), str((user["ssh_authorized_keys"] as kotlinx.serialization.json.JsonArray).single()))
        val file0 = (json["write_files"] as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject
        assertEquals("/etc/ssh/sshd_config.d/00-mobile-ollama.conf", str(file0["path"]))
        assertEquals("PasswordAuthentication no\nPermitRootLogin no\n", str(file0["content"]))
    }
}
