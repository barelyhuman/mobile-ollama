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

`./gradlew :agent:test :runner:test :evals:test` plus `./gradlew :evals:run` (scripted; must be 100%), i.e.
`scripts/verify.sh agent`. It is green at every kept iteration. `./gradlew :app:compileDebugKotlin` also passes at
the end: `app/` was not touched and no public signature changed (`ReadFile` gained a defaulted parameter).

## Iterations

Pass counts are scripted: tuning = non-held-out scenarios, held-out = scenarios marked `heldOut`.

| # | New scenarios | Harness change | Tuning before -> after | Held-out before -> after | Kept? |
|---|---|---|---|---|---|
| 0 | 3 held-out (above) | none (adds `Scenario.setup`) | 22/22 -> 22/22 | 4/4 -> 7/7 (3 added) | yes |
| 1 | `edit-crlf-file`, `edit-with-pasted-line-numbers` (probes), `ambiguous-delete-asks-first` | `edit_file` repairs two invisible mismatches | 23/25 -> 25/25 | 7/7 -> 7/7 | yes |
| 2 | `args-with-foreign-names`, `run-command-with-cmd-arg` (probes), `fix-failure-after-noisy-output` | argument-name aliases in `validateArgs` | 26/28 -> 28/28 | 7/7 -> 7/7 | yes |
| 3 | `grep-for-calls-with-paren` (probe, measured by tool errors), `recover-from-failed-command` | `grep` searches an invalid regex as literal text | 30/30 -> 30/30; probe tool errors 1 -> 0 | 7/7 -> 7/7 | yes |
| 4 | `edit-in-wide-file` (probe, measured by a transcript test), `grep-past-the-match-cap`† | `read_file` pages by size as well as lines | 32/32 -> 32/32; transcript test fail -> pass | 7/7 -> 7/7 | yes |
| 5 | `edit-tab-indented-file` (probe, measured by a transcript test), `nested-yaml-edit-two-files`† | `edit_file` "not found" shows the same text with its real whitespace | 34/34 -> 34/34; transcript test fail -> pass | 7/7 -> 7/7 | yes |

† Added after the fact. Iterations 4 and 5 first had one scenario each, below the 2-4 per iteration the loop
calls for. These two regression guards were added at the end and measured against the code from *before* the
change: `FileTools.kt` as of 3cdb3cd for iteration 4 and 871c2c4 for iteration 5. Both passed there and pass now,
so the "before" counts above include them. Neither guard influenced a change.

Stopped after iteration 5 of a possible 6. The remaining candidates were prompt changes, and a scripted gate cannot
measure a prompt change (the script ignores the prompt), so making one would break the "keep only if measured"
rule. None of the five harness changes was reverted: each was checked against the gate, the tuning and held-out
counts and its own test, and none made any of them worse. Nothing was tried and thrown away, so there is no
revert to report. That is partly because the scripted gate is a weak filter: it can show that a change helps
the harness, but it cannot catch a change that confuses a real model.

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

### Iteration 2: argument names from other harnesses

Before (scripted):

```
args-with-foreign-names FAIL  steps=3  calls=2  errors=2  COMPLETED: print("Goodbye, world")
run-command-with-cmd-arg FAIL  steps=2  calls=1  errors=1  COMPLETED:
fix-failure-after-noisy-output PASS  steps=5  calls=4  errors=0
33/35 passed
```

Models trained on other agents' tools send `file_path`, `old_str`/`new_str` or `cmd`. The call was otherwise right
but got "missing 'path'", which costs a step at best and derails weaker models.

Change (`Tool.kt`, `resolveAliases`): before validation, rename a known alias to the declared name. It applies only
when the tool declares that name, the declared name is absent, the alias is not itself a declared param, and
exactly one alias is present (no guessing between two). Aliases: `path` <- `file_path`/`filepath`/`file`/`filename`,
`old_string` <- `old_str`/`old_text`, `new_string` <- `new_str`/`new_text`, `command` <- `cmd`. Validation runs in
the loop, so remote runner tools get it too. The normalized args (used by the repeat detector) carry the declared
names.

`fix-failure-after-noisy-output` (the assertion fails after ~100 KB of output) passed before and after. It guards
`run_command` keeping the tail of long output.

After: 35/35. Kept.

### Iteration 3: searching for code as typed

Before (scripted): the file check passed, but the run had a tool error, and the new scenario test failed:

```
grep-for-calls-with-paren PASS  steps=4  calls=3  errors=1
ScenariosTest > searching for code text with a paren is not a tool error FAILED
```

A model looking for calls types `total(`, which is an invalid regex, and got "error: invalid regex". A fixed
script cannot show the lost step, because its next step does not depend on what grep returned. So this probe is
measured by tool errors: a test asserts the scripted run has none.

Change (`FileTools.kt`, `Grep`): an invalid pattern is searched as literal text, and the output starts with
`[invalid regex (...); searched for the literal text instead]`. Valid regexes behave as before.

`recover-from-failed-command` (`make test` fails with no Makefile, then `python3 -m unittest`) passed before and
after. It guards the case where a failing command is not a tool error, so the model must read the output.

After: 37/37, probe tool errors 0. Kept.

### Iteration 4: a page of long lines lost its "continue" footer

Before (scripted): the file check passed, but the new transcript test failed:

```
edit-in-wide-file      PASS  steps=5  calls=4  errors=0
ScenariosTest > a wide file's first read fits the output cap and says where to continue FAILED
```

`read_file` returns up to 400 lines, but the agent loop cuts every tool result at 8,000 characters. With ~130-char
lines (CSV, logs, minified code) the read was cut mid-line around line 60, with
`[output truncated at 8000 characters]` and no offset. The `use offset=N to continue` footer was cut away, so the
model could not tell where to resume.

Change (`FileTools.kt`, `ReadFile`): also stop at about 7,500 characters (below the loop cap, like `run_command`),
always on a whole line, with an accurate footer. A single line longer than that is shown cut, with a note to use
grep. The tool description now says pages come back with a continue offset and that line numbers are not part of
the file (this also helps with the iteration 1 problem). Short-line files read exactly as before.

After: 38/38 and the transcript test passes. Kept.

### Iteration 5: "not found" because of indentation

Before (scripted, measured with the fix temporarily removed): the file check passed because the script retries
with the right text, but the new transcript test failed:

```
edit-tab-indented-file PASS  steps=4  calls=3  errors=1
ScenariosTest > an edit that misses on indentation is shown the real text FAILED
```

The most common `old_string` miss is whitespace: spaces where the file has tabs, or the wrong indent depth.
The error said only "whitespace must match exactly", so the model had to re-read the file and guess again.

Change (`FileTools.kt`, `nearMisses`): when `old_string` is not found, look for lines that equal its lines with
leading and trailing whitespace ignored, and show up to three such blocks verbatim with their line numbers, so the
model can copy the real text. Nothing is edited automatically: re-indenting is not safe in Python or YAML. If
nothing is similar, the error is unchanged.

After: 39/39 and the transcript test passes. Kept.

## Totals

- Scripted gate: 26/26 at the start -> 41/41 at the end (15 scenarios added: 3 held-out, 12 tuning).
- Tuning scenarios: 22/22 -> 34/34. Four tuning scenarios failed their file check before their fix. Three more
  passed their file check but failed a test on tool errors or the transcript before their fix.
- Held-out: 4/4 -> 7/7, never below 100% in any iteration. In scripted mode this only shows that nothing regressed.
- Kept 5 harness changes, reverted 0.

## What remains unmeasured

- **Model gains.** No live runs were made (no `OLLAMA_API_KEY`). Whether these changes raise a real model's pass
  rate is unknown. Suggested first live run (about 60 model calls): `--only` takes one exact name, so run each new
  scenario once, then the full set at `--runs 3` to compare with the 2026-11-29 table in EVALS.md:

  ```sh
  ./gradlew :evals:installDist
  for s in find-bug-from-symptom git-feature-branch move-function-between-modules edit-crlf-file \
      edit-with-pasted-line-numbers ambiguous-delete-asks-first args-with-foreign-names run-command-with-cmd-arg \
      fix-failure-after-noisy-output grep-for-calls-with-paren recover-from-failed-command edit-in-wide-file \
      grep-past-the-match-cap edit-tab-indented-file nested-yaml-edit-two-files; do
    evals/build/install/evals/bin/evals --live gpt-oss:20b --only "$s" --runs 1
  done
  ```

  The probes `edit-crlf-file`, `edit-with-pasted-line-numbers`, `args-with-foreign-names` and
  `run-command-with-cmd-arg` are built from model mistakes, so a model that does not make that mistake passes them
  with or without the fix. Live, they show whether the harness copes, not whether the fix was needed.
- **Silent repairs.** Aliases and the CRLF/gutter repairs are applied silently or with a short note. A model could
  come to rely on them. That is harmless here, but it is not measured.
- **Prompt changes.** None were made, because the scripted gate cannot measure them.
- **Held-out with a model.** The three new held-out scenarios have only been run with their ideal scripts.
