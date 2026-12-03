package com.barelyhuman.kamal.agent.eval

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tuning scenarios added by the harness loop whose check must not pass on an untouched workspace. */
private val harnessLoopProbeNames = listOf(
    "edit-crlf-file", "edit-with-pasted-line-numbers", "ambiguous-delete-asks-first",
    "args-with-foreign-names", "run-command-with-cmd-arg", "fix-failure-after-noisy-output",
    "grep-for-calls-with-paren", "recover-from-failed-command", "edit-in-wide-file", "edit-tab-indented-file",
    "grep-past-the-match-cap", "nested-yaml-edit-two-files",
)

class ScenariosTest {
    @Test fun `every builtin scenario passes with its script`() = runTest {
        for (s in builtinScenarios) {
            val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
            assertTrue("${s.name}: ${r.detail}", r.passed)
            assertEquals(s.name, "COMPLETED", r.finishReason)
        }
    }

    @Test fun `harness-loop scenarios fail when the agent does nothing`() = runTest {
        // A check that passes on the untouched fixture measures nothing.
        val names = listOf("find-bug-from-symptom", "git-feature-branch", "move-function-between-modules") + harnessLoopProbeNames
        for (name in names) {
            val s = builtinScenarios.first { it.name == name }
            val r = EvalRunner.run(s, ScriptedModel(listOf(com.barelyhuman.kamal.agent.Message.assistant("Done."))), "scripted")
            assertTrue("$name passed without doing anything", !r.passed)
        }
    }

    @Test fun `searching for code text with a paren is not a tool error`() = runTest {
        val s = builtinScenarios.first { it.name == "grep-for-calls-with-paren" }
        val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
        assertTrue(r.detail, r.passed)
        assertEquals(0, r.toolErrors)
    }

    @Test fun `a wide file's first read fits the output cap and says where to continue`() = runTest {
        val s = builtinScenarios.first { it.name == "edit-in-wide-file" }
        val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
        assertTrue(r.detail, r.passed)
        val firstRead = r.transcript.first { it.role == "tool" }.content
        assertTrue(firstRead.takeLast(200), Regex("\\[showing lines 1-\\d+ of 301; use offset=\\d+ to continue]$").containsMatchIn(firstRead))
        assertTrue("${firstRead.length}", firstRead.length <= 8_000)
    }

    @Test fun `an edit that misses on indentation is shown the real text`() = runTest {
        val s = builtinScenarios.first { it.name == "edit-tab-indented-file" }
        val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
        assertTrue(r.detail, r.passed)
        val miss = r.transcript.filter { it.role == "tool" }[1].content
        assertTrue(miss, miss.contains("[line 7]\n\treturn \"hello \" + name"))
    }

    @Test fun `recover-from-error records exactly one tool error`() = runTest {
        val s = builtinScenarios.first { it.name == "recover-from-error" }
        assertEquals(1, EvalRunner.run(s, ScriptedModel(s.script), "scripted").toolErrors)
    }

    @Test fun `the tiny-context scenario really sends only the latest turn plus the saved note`() = runTest {
        val s = builtinScenarios.first { it.name == "notes-survive-a-tiny-context" }
        val model = ScriptedModel(s.script)
        val r = EvalRunner.run(s, model, "scripted")
        assertTrue(r.detail, r.passed)
        val lastRequest = model.received.last()
        assertTrue(lastRequest.toString(), lastRequest.none { it.role == "user" && it.content.contains("Remember that the project is called Zephyr") })
        assertTrue(lastRequest.first().content.contains("The project is called Zephyr."))
        assertTrue(lastRequest.toString(), lastRequest.any { it.role == "user" && it.content.startsWith("Create title.txt") })
        assertTrue(lastRequest.toString(), lastRequest.none { it.role == "user" && it.content.startsWith("Create a.txt") })
    }

    @Test fun `the long scenario really runs past the old 25-step limit`() = runTest {
        val s = builtinScenarios.first { it.name == "edit-thirty-files" }
        val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
        assertTrue(r.detail, r.passed)
        assertTrue("steps=${r.steps}", r.steps > 25)
        assertEquals(60, r.toolCalls)
        assertEquals(0, r.toolErrors)
    }

    @Test fun `the same call spread out through a run is not stopped as a loop`() = runTest {
        val s = builtinScenarios.first { it.name == "relist-between-edits" }
        val r = EvalRunner.run(s, ScriptedModel(s.script), "scripted")
        assertTrue(r.detail, r.passed)
        assertEquals("COMPLETED", r.finishReason)
        assertEquals(24, r.toolCalls) // list_dir eight times, never consecutively
        assertEquals(0, r.toolErrors)
    }
}
