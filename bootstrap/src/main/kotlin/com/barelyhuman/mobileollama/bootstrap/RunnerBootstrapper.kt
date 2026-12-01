package com.barelyhuman.mobileollama.bootstrap

import com.barelyhuman.mobileollama.agent.PinnedTls
import java.security.SecureRandom

class BootstrapException(message: String) : Exception(message)

/** Where the runner listens on the new machine. */
data class RunnerInstall(
    val port: Int = 8443,
    /** What the phone will use to reach the machine. Defaults to the host used for SSH. */
    val publicHost: String? = null,
)

/** Everything the app keeps from setup. The SSH credentials are not part of it and are discarded. */
data class BootstrapResult(val url: String, val token: String, val certSha256: String, val version: String)

/**
 * One-time setup of a Debian or Ubuntu machine: install what the agent needs, upload the runner, give it a
 * self-signed certificate and a random token, and start it as an unprivileged systemd service. SSH is only
 * used for this. Afterwards the app talks HTTPS and pins the certificate whose fingerprint is read here.
 *
 * Secrets (token, keystore password) travel as uploaded files, never on a command line. Running it again
 * replaces the certificate and token, so the app must be given the new result.
 */
class RunnerBootstrapper(
    private val dist: ByteArray,
    private val install: RunnerInstall = RunnerInstall(),
    private val random: SecureRandom = SecureRandom(),
    /** Pause before re-opening a lost connection; the phone's network may be switching. */
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    private var report: (String) -> Unit = {}

    fun run(shell: RemoteShell, sshHost: String, progress: (String) -> Unit = {}): BootstrapResult {
        report = progress
        val publicHost = install.publicHost ?: sshHost
        require(HOST.matches(publicHost)) { "that does not look like a host name or IP address" }
        require(install.port in 1024..65535) { "port must be between 1024 and 65535" }

        progress("Checking the machine")
        val probe = parse(step(shell, "check the machine", PROBE))
        val root = probe["uid"] != "0"
        if (probe["apt"] != "1" || probe["systemd"] != "1") {
            throw BootstrapException("This machine is not supported yet: setup needs Debian or Ubuntu with systemd (found ${probe["os"] ?: "an unknown system"}).")
        }
        if (root && probe["sudo"] != "1") {
            throw BootstrapException("Setup needs to log in as root, or as a user with passwordless sudo. ${probe["user"] ?: "This user"} has neither.")
        }

        progress("Installing Java, git, Python and build tools (this can take a few minutes)")
        step(shell, "install packages", INSTALL_PACKAGES, root, timeout = 1_200)

        progress("Creating the runner user")
        step(shell, "create the runner user", CREATE_USER, root)

        progress("Uploading the runner")
        resilient(shell, "upload the runner") { shell.upload(dist, "/tmp/mobile-ollama-runner.tar.gz", "0644") }
        step(shell, "unpack the runner", UNPACK, root)

        progress("Creating the access token and certificate")
        val token = randomHex(32)
        val keystorePassword = randomHex(24)
        resilient(shell, "upload the settings") {
            shell.upload("RUNNER_TOKEN=$token\nRUNNER_TLS_PASSWORD=$keystorePassword\n".toByteArray(), ENV_UPLOAD, "0600")
            shell.upload(unitFile().toByteArray(), UNIT_UPLOAD, "0644")
        }
        val certOutput = step(shell, "create the certificate", certScript(publicHost), root)
        val fingerprint = parse(certOutput)["fingerprint"]?.let(PinnedTls::normalize)
            ?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            ?: throw BootstrapException("Could not read the certificate fingerprint from the machine.")

        progress("Starting the runner")
        val started = parse(step(shell, "start the runner", startScript(), root, timeout = 120))
        return BootstrapResult(
            url = "https://${if (':' in publicHost) "[$publicHost]" else publicHost}:${install.port}",
            token = token,
            certSha256 = fingerprint,
            version = started["version"] ?: "unknown",
        )
    }

    private fun step(shell: RemoteShell, what: String, script: String, root: Boolean = false, timeout: Int = 300): String {
        val result = resilient(shell, what) { shell.exec("set -eu\n$script", root, timeout) }
        if (!result.ok) {
            val tail = result.output.trim().lines().takeLast(12).joinToString("\n")
            throw BootstrapException("Could not $what (exit ${result.exitCode}).\n$tail".trim())
        }
        return result.output
    }

    /**
     * Every step can safely run twice, so when the connection drops mid-step (phone network change, a router
     * forgetting a quiet connection) we reconnect and run it again instead of abandoning a half-set-up machine.
     */
    private fun <T> resilient(shell: RemoteShell, what: String, block: () -> T): T {
        var lost = 0
        while (true) {
            try {
                return block()
            } catch (e: SshLostException) {
                if (++lost > MAX_RECONNECTS) throw BootstrapException("Lost the connection while trying to $what, and could not get it back (${e.message}).")
                report("Connection lost during \"$what\" (${e.message}); reconnecting (attempt $lost of $MAX_RECONNECTS)")
                pause(3_000L * lost)
                try { shell.reconnect() } catch (r: SshException) { report("Could not reconnect yet: ${r.message}") }
            }
        }
    }

    private fun parse(output: String): Map<String, String> =
        output.lines().filter { it.matches(Regex("[a-z_]+=.*")) }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }

    private fun randomHex(bytes: Int) = ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun certScript(host: String): String {
        val san = if (IP.matches(host) || ':' in host) "IP:$host" else "DNS:$host"
        return """
            install -d -m 750 -o root -g mobile-runner /etc/mobile-ollama-runner
            install -m 600 -o root -g root /tmp/mobile-ollama-runner.env /etc/mobile-ollama-runner.env
            install -m 644 -o root -g root /tmp/mobile-ollama-runner.service /etc/systemd/system/mobile-ollama-runner.service
            rm -f /tmp/mobile-ollama-runner.env /tmp/mobile-ollama-runner.service
            cd /etc/mobile-ollama-runner
            set -a; . /etc/mobile-ollama-runner.env; set +a
            openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 3650 -subj "/CN=mobile-ollama-runner" \
              -addext "subjectAltName=$san" -keyout key.pem -out cert.pem 2>/dev/null
            openssl pkcs12 -export -name runner -inkey key.pem -in cert.pem -out runner.p12 -passout env:RUNNER_TLS_PASSWORD
            rm -f key.pem
            chown mobile-runner:mobile-runner runner.p12; chmod 600 runner.p12; chmod 644 cert.pem
            echo "fingerprint=$(openssl x509 -in cert.pem -noout -fingerprint -sha256 | cut -d= -f2)"
        """.trimIndent()
    }

    private fun startScript(): String = """
        if command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q "Status: active"; then ufw allow ${install.port}/tcp >/dev/null; fi
        systemctl daemon-reload
        systemctl enable mobile-ollama-runner.service >/dev/null 2>&1
        systemctl restart mobile-ollama-runner.service
        for i in $(seq 1 60); do
          if out=$(curl -sk --max-time 3 https://127.0.0.1:${install.port}/v1/health); then
            echo "version=$(echo "${'$'}out" | sed -n 's/.*"version":"\([^"]*\)".*/\1/p')"
            exit 0
          fi
          sleep 1
        done
        journalctl -u mobile-ollama-runner.service -n 25 --no-pager || true
        echo "the runner did not start" >&2
        exit 1
    """.trimIndent()

    private fun unitFile() = """
        [Unit]
        Description=mobile-ollama runner
        After=network-online.target
        Wants=network-online.target

        [Service]
        User=mobile-runner
        Group=mobile-runner
        EnvironmentFile=/etc/mobile-ollama-runner.env
        Environment=RUNNER_ROOT=/var/lib/mobile-ollama-runner/workspaces
        Environment=RUNNER_PORT=${install.port}
        Environment=RUNNER_TLS_KEYSTORE=/etc/mobile-ollama-runner/runner.p12
        ExecStart=/opt/mobile-ollama-runner/bin/runner
        Restart=on-failure
        RestartSec=3
        NoNewPrivileges=true
        PrivateTmp=true
        ProtectSystem=strict
        ProtectHome=true
        ReadWritePaths=/var/lib/mobile-ollama-runner

        [Install]
        WantedBy=multi-user.target
    """.trimIndent() + "\n"

    companion object {
        private const val MAX_RECONNECTS = 3

        private const val ENV_UPLOAD = "/tmp/mobile-ollama-runner.env"
        private const val UNIT_UPLOAD = "/tmp/mobile-ollama-runner.service"
        private val HOST = Regex("[A-Za-z0-9.:-]{1,253}")
        private val IP = Regex("\\d{1,3}(\\.\\d{1,3}){3}")

        private val PROBE = """
            . /etc/os-release 2>/dev/null || true
            echo "os=${'$'}{PRETTY_NAME:-unknown}"
            echo "uid=$(id -u)"
            echo "user=$(id -un)"
            echo "apt=$(command -v apt-get >/dev/null 2>&1 && echo 1 || echo 0)"
            echo "systemd=$([ -d /run/systemd/system ] && echo 1 || echo 0)"
            echo "sudo=$(sudo -n true >/dev/null 2>&1 && echo 1 || echo 0)"
        """.trimIndent()

        // Fresh machines often run unattended upgrades (holding the dpkg lock) and mirrors drop connections,
        // so wait for the lock, let apt retry downloads, and retry the whole install a few times.
        private val INSTALL_PACKAGES = """
            export DEBIAN_FRONTEND=noninteractive
            # A dropped connection can leave a half-finished install behind; finish it before starting over.
            dpkg --configure -a >/dev/null 2>&1 || true
            APT="apt-get -o Acquire::Retries=5 -o DPkg::Lock::Timeout=300 -qq"
            for attempt in 1 2 3; do
              if ${'$'}APT update && ${'$'}APT install -y --fix-missing openjdk-17-jre-headless git python3 python3-pip python3-venv build-essential curl ca-certificates openssl ripgrep jq unzip; then
                exit 0
              fi
              echo "package install failed (attempt ${'$'}attempt of 3)" >&2
              sleep 10
            done
            exit 1
        """.trimIndent()

        private val CREATE_USER = """
            id mobile-runner >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/mobile-ollama-runner --shell /usr/sbin/nologin mobile-runner
            install -d -m 750 -o mobile-runner -g mobile-runner /var/lib/mobile-ollama-runner/workspaces
        """.trimIndent()

        private val UNPACK = """
            rm -rf /opt/mobile-ollama-runner
            install -d -m 755 /opt/mobile-ollama-runner
            tar xf /tmp/mobile-ollama-runner.tar.gz -C /opt/mobile-ollama-runner --strip-components=1 # GNU tar detects gzip or plain tar itself
            chown -R root:root /opt/mobile-ollama-runner
            chmod +x /opt/mobile-ollama-runner/bin/runner
            rm -f /tmp/mobile-ollama-runner.tar.gz
        """.trimIndent()
    }
}
