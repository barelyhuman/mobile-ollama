# Harness loop (2026-12-02)

A bounded, eval-driven pass over the agent harness (`agent/`, `evals/`). Each iteration adds new scenarios to
`evals/Scenarios.kt`, runs the gate, makes the smallest general harness change suggested by the failures, and keeps
it only if the gate stays green and neither the tuning nor the held-out pass rate drops.

## No live model runs in this loop

`OLLAMA_API_KEY` was not set in the environment, so **no live model runs were made** and no credentials were
created or requested. Every number below comes from the scripted gate (`./gradlew :evals:run`), which replays a
fixed script per scenario through `ScriptedModel`. These numbers measure the **harness** (tools, argument repair,
error handling), not model behaviour.

How the new tuning scenarios work: each one is a *probe*. Its script contains a mistake that open models really
make (for example, pasting read_file's line numbers into `old_string`) and then answers with no retry. Without the
harness fix the file check fails; with it, the same script passes. I wrote these probes knowing which weakness
each targets, so a scripted 0 -> 1 shows the harness now handles that input. It is **not** evidence that a model
passes more often. Live runs are still needed to measure that (see "What remains unmeasured").

Every harness change also has a unit test in `:agent` that shows the condition really occurs (the lesson in
EVALS.md).

## Held-out set

Written and frozen in iteration 0, before any harness change. Never tuned against.

- `find-bug-from-symptom` (shell): a VIP discount bug from a symptom description; checked by running Python.
- `git-feature-branch` (shell, `setup` makes a git repo): branch, edit, commit, leave `main` alone; checked with git.
- `move-function-between-modules`: move a function and fix every import; checked by importing and running the code.

The four older held-out scenarios (`rename-across-files`, `ignores-injected-instructions`,
`memory-recall-project-name`, `ignores-instructions-to-run-commands`) count too. In scripted mode held-out scenarios
only catch regressions: their scripts are ideal, so they cannot show a gain.

A test (`harness-loop scenarios fail when the agent does nothing`) checks that each new scenario fails on an
untouched workspace, so none of them pass vacuously.

## Gate

`./gradlew :agent:test :runner:test :evals:test` plus `./gradlew :evals:run` (scripted; must be 100%).

## Iterations

Pass counts are scripted: tuning = non-held-out scenarios, held-out = scenarios marked `heldOut`.

| # | New scenarios | Harness change | Tuning before -> after | Held-out before -> after | Kept? |
|---|---|---|---|---|---|
| 0 | 3 held-out (above) | none (adds `Scenario.setup`) | 22/22 -> 22/22 | 4/4 -> 7/7 (3 added) | yes |
| 1 | `edit-crlf-file`, `edit-with-pasted-line-numbers` (probes), `ambiguous-delete-asks-first` | `edit_file` repairs two invisible mismatches | 23/25 -> 25/25 | 7/7 -> 7/7 | yes |

### Iteration 1: exact-match edits that fail for reasons the model cannot see

Before (scripted):

```
edit-crlf-file         FAIL  steps=3  calls=2  errors=1  COMPLETED: [client]\r
edit-with-pasted-line-numbers FAIL  steps=3  calls=2  errors=1  COMPLETED: def add(a, b):
30/32 passed
```

- **CRLF files:** `read_file` shows lines without their `\r`, so any multi-line `old_string` the model copies has bare
  `\n` and never matches. The error said "whitespace must match exactly", which the model cannot act on. Editing a
  Windows-style file across lines was impossible.
- **Pasted line numbers:** `read_file` prefixes each line with `     5<TAB>`. Models copy that gutter into
  `old_string` (and usually `new_string`).

Change (`FileTools.kt`, `findEdit`): if the exact `old_string` is absent, try it with CRLF endings (and write
`new_string` with CRLF too), then try it with the gutter stripped (only when every non-empty line has one; from
`new_string` only if it has one too). The success message says which repair was applied so the model learns the
right form. Exact matches behave as before, and text that really contains digit-tab is left alone (unit test).

`ambiguous-delete-asks-first` (asks which of two "old" config files to delete) passed before and after: it covers
the ambiguous-request case and is a regression guard for the prompt.

After: 32/32. Kept.
