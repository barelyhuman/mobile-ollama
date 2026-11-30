package com.barelyhuman.mobileollama.agent

import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs a shell command in the workspace. JVM-only and not offered on the phone: it is served by the
 * remote runner, which runs as an unprivileged user inside a container.
 *
 * The environment is scrubbed (nothing inherited except PATH), so secrets in the runner's own
 * environment, such as its access token, are not visible to commands.
 */
class RunCommand(
    private val ws: Workspace,
    /** Kept below the agent loop's own tool-output cap so the loop does not cut the tail (where failures show up). */
    private val maxOutputChars: Int = 7_500,
) : Tool {
    override val name = "run_command"
    override val description =
        "Run a shell command with bash in the workspace and get its output and exit code. Use it to run tests, builds, git and scripts. " +
            "Each call is a fresh shell (cd and variables do not persist) and there is no keyboard input."
    override val readOnly = false
    override val params = listOf(
        Param("command", ParamType.STRING, "The bash command line"),
        Param("timeout_seconds", ParamType.INTEGER, "Kill the command after this many seconds (default 120, max 600)", required = false),
    )

    override suspend fun execute(args: Args): ToolResult {
        val command = args.string("command")
        if (command.isBlank()) throw ToolException("error: command is empty")
        val timeoutSeconds = (args.intOrNull("timeout_seconds") ?: 120).coerceIn(1, 600)

        val builder = ProcessBuilder("bash", "-c", command)
            .directory(ws.root)
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        builder.environment().apply { clear(); putAll(baseEnvironment(ws.root)) }
        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw ToolException("error: could not start bash: ${e.message}")
        }

        val capture = OutputCapture(maxOutputChars)
        val reader = thread(isDaemon = true, name = "run_command-output") {
            InputStreamReader(process.inputStream, Charsets.UTF_8).use { r ->
                val buf = CharArray(4096)
                while (true) {
                    val n = try { r.read(buf) } catch (_: IOException) { -1 }
                    if (n < 0) break
                    capture.append(buf, n)
                }
            }
        }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds.toLong())
        var timedOut = false
        try {
            while (process.isAlive) {
                if (System.nanoTime() > deadline) { timedOut = true; break }
                delay(25) // cancellable: stopping the run reaches the finally below and kills the process
            }
        } finally {
            if (process.isAlive) killTree(process)
        }
        process.waitFor(2, TimeUnit.SECONDS)
        reader.join(2_000) // a backgrounded child can keep the pipe open; do not wait on it forever

        val output = capture.text().trimEnd()
        val footer = if (timedOut) "[timed out after $timeoutSeconds seconds; the command was killed]" else "[exit code ${process.exitValue()}]"
        return ToolResult(if (output.isEmpty()) footer else "$output\n$footer", isError = timedOut)
    }

    private fun killTree(process: Process) {
        process.descendants().forEach { it.destroyForcibly() }
        process.destroyForcibly()
    }

    private fun baseEnvironment(home: File): Map<String, String> = mapOf(
        "PATH" to (System.getenv("PATH") ?: "/usr/local/bin:/usr/bin:/bin"),
        "HOME" to home.path,
        "LANG" to "C.UTF-8",
        "TERM" to "dumb",
        "GIT_AUTHOR_NAME" to "Agent", "GIT_AUTHOR_EMAIL" to "agent@localhost",
        "GIT_COMMITTER_NAME" to "Agent", "GIT_COMMITTER_EMAIL" to "agent@localhost",
        "GIT_TERMINAL_PROMPT" to "0",
        "PYTHONDONTWRITEBYTECODE" to "1",
    )
}

/** Keeps the start and the end of long output (failures are usually at the end) and notes what was left out. */
internal class OutputCapture(private val limit: Int) {
    private val headLimit = limit / 2
    private val tailLimit = limit - headLimit
    private val head = StringBuilder()
    private val tail = StringBuilder()
    private var dropped = 0L

    @Synchronized fun append(buf: CharArray, n: Int) {
        var from = 0
        if (head.length < headLimit) {
            val take = minOf(n, headLimit - head.length)
            head.append(buf, 0, take)
            from = take
        }
        if (from < n) {
            tail.append(buf, from, n - from)
            if (tail.length > tailLimit * 2) {
                val cut = tail.length - tailLimit
                dropped += cut
                tail.delete(0, cut)
            }
        }
    }

    @Synchronized fun text(): String {
        var omitted = dropped
        val end = if (tail.length > tailLimit) {
            omitted += tail.length - tailLimit
            tail.substring(tail.length - tailLimit)
        } else tail.toString()
        return if (omitted == 0L) head.toString() + end else "$head\n[... $omitted characters omitted ...]\n$end"
    }
}
