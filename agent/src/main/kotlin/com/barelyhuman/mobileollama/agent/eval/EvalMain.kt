package com.barelyhuman.mobileollama.agent.eval

import com.barelyhuman.mobileollama.agent.AgentJson
import com.barelyhuman.mobileollama.agent.ModelClient
import com.barelyhuman.mobileollama.agent.OllamaModelClient
import com.barelyhuman.mobileollama.agent.ModelOptions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val USAGE = """usage: eval [--live MODEL] [--base-url URL] [--runs N] [--only NAME] [--out DIR]
  Without --live, replays each scenario's script through a fake model (a harness regression check;
  must pass 100%). With --live, runs the real model; set OLLAMA_API_KEY for Ollama Cloud."""

fun main(args: Array<String>) {
    if (args.size % 2 != 0) { System.err.println(USAGE); exitProcess(2) }
    val opts = args.toList().chunked(2).associate { (k, v) -> k to v }
    val live = opts["--live"]
    val baseUrl = opts["--base-url"] ?: "https://ollama.com"
    val runs = opts["--runs"]?.toIntOrNull() ?: 1
    val scenarios = builtinScenarios.filter { opts["--only"] == null || it.name == opts["--only"] }
    val apiKey = System.getenv("OLLAMA_API_KEY")?.takeIf { it.isNotBlank() }
    if (live != null && apiKey == null && baseUrl.startsWith("https://ollama.com")) {
        System.err.println("OLLAMA_API_KEY is not set; Ollama Cloud will reject the requests.")
        exitProcess(2)
    }

    val records = runBlocking {
        buildList {
            for (s in scenarios) repeat(if (live == null) 1 else runs) { n ->
                val model: ModelClient = live?.let { OllamaModelClient(baseUrl, it, apiKey, ModelOptions(seed = n)) }
                    ?: ScriptedModel(s.script)
                val r = EvalRunner.run(s, model, live ?: "scripted")
                println("%-22s %-5s steps=%-2d calls=%-2d errors=%-2d %s".format(
                    r.scenario + if (r.heldOut) "*" else "", if (r.passed) "PASS" else "FAIL",
                    r.steps, r.toolCalls, r.toolErrors, if (r.passed) "" else "${r.finishReason}: ${r.detail.lineSequence().firstOrNull().orEmpty().take(80)}",
                ))
                add(r)
            }
        }
    }

    val passed = records.count { it.passed }
    println("\n$passed/${records.size} passed" + if (records.any { it.heldOut }) "  (* = held out; do not tune against)" else "")
    val out = File(opts["--out"] ?: "eval-results").apply { mkdirs() }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    File(out, "$stamp-${live?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: "scripted"}.jsonl")
        .writeText(records.joinToString("\n") { AgentJson.encodeToString(it) } + "\n")
    if (live == null && passed != records.size) exitProcess(1)
}
