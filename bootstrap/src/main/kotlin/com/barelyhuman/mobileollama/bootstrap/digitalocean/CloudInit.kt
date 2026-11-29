package com.barelyhuman.mobileollama.bootstrap.digitalocean

import com.barelyhuman.mobileollama.bootstrap.SshKeyMaterial

/**
 * The first-boot configuration for a new droplet. It creates a throwaway `setup` user that only our one-time key
 * can log in as, and installs a host key the app chose, so the app knows exactly which key the server must
 * present and never has to trust a fingerprint it merely saw.
 */
object CloudInit {
    const val SETUP_USER = "setup"

    fun userData(loginKey: SshKeyMaterial, hostKey: SshKeyMaterial): String = buildString {
        appendLine("#cloud-config")
        // Only RSA host keys exist, so the one key the server can offer is the one we chose.
        appendLine("ssh_genkeytypes: [rsa]")
        appendLine("ssh_deletekeys: true")
        appendLine("ssh_keys:")
        appendLine("  rsa_private: |")
        hostKey.privateKeyPem().trimEnd().lines().forEach { appendLine("    $it") }
        appendLine("  rsa_public: \"${hostKey.publicKeyLine("mobile-ollama-host")}\"")
        appendLine("users:")
        appendLine("  - name: $SETUP_USER")
        appendLine("    shell: /bin/bash")
        appendLine("    lock_passwd: true")
        appendLine("    sudo: \"ALL=(ALL) NOPASSWD:ALL\"")
        appendLine("    ssh_authorized_keys:")
        appendLine("      - \"${loginKey.publicKeyLine("mobile-ollama-setup")}\"")
        appendLine("write_files:")
        appendLine("  - path: /etc/ssh/sshd_config.d/00-mobile-ollama.conf")
        appendLine("    content: |")
        appendLine("      PasswordAuthentication no")
        appendLine("      PermitRootLogin no")
        appendLine("runcmd:")
        appendLine("  - [ systemctl, restart, ssh ]")
    }
}
