package com.barelyhuman.mobileollama.runner

import java.io.File
import kotlin.system.exitProcess

/**
 * Configuration comes from the environment:
 *   RUNNER_TOKEN  required, at least 32 characters (generate one: openssl rand -hex 32)
 *   RUNNER_ROOT   workspaces folder (default /workspace)
 *   RUNNER_PORT   default 8080
 *   RUNNER_BIND   default 0.0.0.0
 *   RUNNER_TLS_KEYSTORE / RUNNER_TLS_PASSWORD   serve HTTPS from this PKCS12 file (recommended; plain http otherwise)
 */
fun main() {
    val token = System.getenv("RUNNER_TOKEN").orEmpty()
    if (token.length < 32) {
        System.err.println("RUNNER_TOKEN must be set to at least 32 characters. Generate one with: openssl rand -hex 32")
        exitProcess(2)
    }
    val server = RunnerServer(
        token = token,
        root = File(System.getenv("RUNNER_ROOT") ?: "/workspace"),
        host = System.getenv("RUNNER_BIND") ?: "0.0.0.0",
        port = System.getenv("RUNNER_PORT")?.toIntOrNull() ?: 8080,
        tls = System.getenv("RUNNER_TLS_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { TlsConfig(File(it), System.getenv("RUNNER_TLS_PASSWORD").orEmpty()) },
    ).start()
    println("mobile-ollama runner listening on port ${server.boundPort}")
    Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
    Thread.currentThread().join()
}
