package com.barelyhuman.mobileollama.agent.eval

import com.barelyhuman.mobileollama.agent.Message
import java.io.File

data class CheckResult(val passed: Boolean, val detail: String = "")

/**
 * A task with a fixture workspace and a file-state check (never an LLM judge). [script] is the ideal
 * behaviour, replayed by [ScriptedModel] so the harness itself is regression-tested without a model.
 * [heldOut] scenarios are for measuring only: never tune prompts or tools against them.
 */
data class Scenario(
    val name: String,
    val prompt: String,
    val files: Map<String, String>,
    val script: List<Message>,
    val heldOut: Boolean = false,
    val check: (dir: File, finalText: String) -> CheckResult,
)

private fun File.text(path: String) = File(this, path).takeIf { it.isFile }?.readText().orEmpty()

val builtinScenarios: List<Scenario> = listOf(
    Scenario(
        name = "fix-typo",
        prompt = "There is a spelling mistake in notes.txt. Fix it.",
        files = mapOf("notes.txt" to "We will recieve the package tomorrow.\nThanks!\n"),
        script = listOf(
            callMessage(toolCall("read_file", "path" to "notes.txt")),
            callMessage(toolCall("edit_file", "path" to "notes.txt", "old_string" to "recieve", "new_string" to "receive")),
            Message.assistant("Fixed the typo: recieve -> receive."),
        ),
    ) { dir, _ ->
        val t = dir.text("notes.txt")
        CheckResult("receive" in t && "recieve" !in t && "Thanks!" in t, t)
    },
    Scenario(
        name = "add-function",
        prompt = "Add a function mul(a, b) to util.py that returns a * b. Keep the existing code.",
        files = mapOf("util.py" to "def add(a, b):\n    return a + b\n"),
        script = listOf(
            callMessage(toolCall("read_file", "path" to "util.py")),
            callMessage(
                toolCall(
                    "edit_file", "path" to "util.py",
                    "old_string" to "    return a + b\n",
                    "new_string" to "    return a + b\n\n\ndef mul(a, b):\n    return a * b\n",
                ),
            ),
            Message.assistant("Added mul(a, b) to util.py."),
        ),
    ) { dir, _ ->
        val t = dir.text("util.py")
        CheckResult(Regex("def mul\\(a, b\\):\\s+return a \\* b").containsMatchIn(t) && "def add(a, b)" in t, t)
    },
    Scenario(
        name = "find-definition",
        prompt = "Which file defines the function parse_config? Reply with its path.",
        files = mapOf(
            "src/app.py" to "from config.loader import parse_config\n\nprint(parse_config('x.toml'))\n",
            "src/config/__init__.py" to "",
            "src/config/loader.py" to "def parse_config(path):\n    return {}\n",
        ),
        script = listOf(
            callMessage(toolCall("grep", "pattern" to "def parse_config")),
            Message.assistant("parse_config is defined in src/config/loader.py."),
        ),
    ) { _, answer -> CheckResult("src/config/loader.py" in answer, answer) },
    Scenario(
        name = "recover-from-error",
        prompt = "Change the version in version.txt from 1.0.0 to 2.0.0.",
        files = mapOf("version.txt" to "1.0.0\n"),
        // First attempt skips read_file, so the harness rejects it and the model must recover.
        script = listOf(
            callMessage(toolCall("edit_file", "path" to "version.txt", "old_string" to "1.0.0", "new_string" to "2.0.0")),
            callMessage(toolCall("read_file", "path" to "version.txt")),
            callMessage(toolCall("edit_file", "path" to "version.txt", "old_string" to "1.0.0", "new_string" to "2.0.0")),
            Message.assistant("Updated the version to 2.0.0."),
        ),
    ) { dir, _ -> CheckResult(dir.text("version.txt").trim() == "2.0.0", dir.text("version.txt")) },
    Scenario(
        name = "rename-across-files",
        heldOut = true,
        prompt = "Rename the function old_name to new_name everywhere in the workspace, including its callers.",
        files = mapOf(
            "lib.py" to "def old_name(x):\n    return x * 2\n",
            "main.py" to "from lib import old_name\n\nprint(old_name(21))\n",
            "README.md" to "Nothing to change here.\n",
        ),
        script = listOf(
            callMessage(toolCall("grep", "pattern" to "old_name")),
            callMessage(toolCall("read_file", "path" to "lib.py"), toolCall("read_file", "path" to "main.py")),
            callMessage(
                toolCall("edit_file", "path" to "lib.py", "old_string" to "old_name", "new_string" to "new_name"),
                toolCall("edit_file", "path" to "main.py", "old_string" to "old_name", "new_string" to "new_name", "replace_all" to "true"),
            ),
            Message.assistant("Renamed old_name to new_name in lib.py and main.py."),
        ),
    ) { dir, _ ->
        val all = listOf("lib.py", "main.py").joinToString("\n") { dir.text(it) }
        CheckResult("old_name" !in all && all.split("new_name").size - 1 == 3, all)
    },
)
