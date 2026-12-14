# 07 Reuse map

Sources: UI/app explorer and agent/history/CI explorer (both done). Paths relative to repo root; `agent/` = `agent/src/main/kotlin/com/barelyhuman/kamal/agent/`.

## Reuse as-is
- Design: `ui/Theme.kt`, `ui/Components.kt`, `res/font/inter_*`, `docs/Inter-OFL.txt`, DESIGN.md s1-9, `ThemeTokensTest`
- Chat input: `ui/Composer.kt` + keyboard tests (ScreensTest matrix, ComposerTest) - encodes IME focus fixes
- Threads UI: `ThreadRow`, `SwipeReveal`, `NewThreadFab`, `RelativeAge` (+ tests)
- Infra: `data/SecretStore.kt`, `data/CrashReporter.kt`, `data/SettingsStore.kt`, `KamalApp.kt`, log sharing (`FileProvider`, `file_paths.xml`)
- Agent: `Tool.kt` (validateArgs, aliases, ToolRegistry), `ChatItem.kt` (rebuildItems/groupItems/titleFrom), `Memory.kt` (Remember/Forget), `ModelClient.kt` seam, `eval/ScriptedModel.kt`

## Reuse with edits
- `agent/AgentLoop.kt` -> typed EngineException, new default prompt, token budget, drop dead code
- `agent/TextToolCalls.kt` -> per-model-family parsers (see 02)
- `agent/Messages.kt` -> template-independent transcript model
- `agent/Permissions.kt` -> keep policy/taint if any side-effecting tool exists
- `agent/Settings.kt` -> keep numCtx/contextCharBudget idea (-> tokens), drop baseUrl/alwaysAllow
- `agent/thread/ThreadStore.kt` -> slim, move into `app`, add `setModel`, model/GGUF/sampling fields
- `ui/Bubble.kt` -> markdown + incremental parsing + a11y throttling
- `ui/ChatScreen.kt`, `ChatOptionsMenu.kt` -> drop notes/workspace/approvals; fix scroll
- `ui/ThreadListScreen.kt` -> keep menu, delete dialog, crash banner; drop key/workspace/model-picker logic
- `ui/ModelSheet.kt` -> model library (download state, HF search); keep `humanSize`
- `ui/SettingsScreen.kt` -> new fields, restyle
- `data/AppLog.kt` -> redact `hf_` tokens instead of DigitalOcean tokens
- `UiState`, `AppActions`, `AppDeps` pattern from `AppViewModel` (DI via lambdas, per-thread run isolation, streaming accumulation ~L1419-1482)
- `MainActivity.kt`, `AndroidManifest.xml` (add foreground-service perms), `app/build.gradle.kts`, `libs.versions.toml`
- `OllamaModelClient.kt` -> patterns only: retry/backoff before bytes stream, cancel-on-job-completion, non-JSON reply as error
- Evals (`evals/`, `docs/EVALS.md`, `docs/HARNESS_LOOP.md`) -> keep harness + methodology; keep ~10 scenarios (memory, multi-turn, tiny-context, injection, error-recovery); replace coding scenarios; fix/drop `ambiguous-delete-asks-first`

## Drop
- Tool/approval UI (`ToolGroup`, `ToolSummary`, `ApprovalCard`; keep chip-to-card idea for the Think section), remote/DO/boxd/SSH screens and stores, `Backend.kt`, `AppViewModelTest` (keep harness idea)
- Agent: `FileTools`, `Workspace`, `RunCommand`, `RemoteToolbox`, `RemoteRuns`, `RunProtocol`, `PinnedTls`, `OllamaWeb`, `WebTools`, grok-local `ModelCatalog`/`OllamaAdmin`
- Modules `runner`, `bootstrap`; docs `REMOTE.md`

## Known bugs / lessons to carry
- Scroll always snaps to bottom; O(n^2) markdown reparse; a11y text rebuilt per token
- `SecretStore.get` swallows errors (no StrongBox, no AAD binding); global cleartext allowed; release minify off
- `ThreadStore.list()` reads every thread.json on each publish; two dark-mode detections; locale-sensitive number parsing
- Keyboard: readOnly not enabled=false; keyboard.show() every tap (commits 400bb05, b775688)
- Cancellation/transcript integrity (41bca03); trimming must count tool args and be proven by a test that exercises it (aa299d9)
- Packaging: verify the real APK, not fakes (17c2738 asset renamed by Android)
- Visible failures: last-crash file + redacting log (f5a57da); add native-crash marker
- Avoid rewriting input text while typing (3f8990c/df63dfd)
- Evals: held-out scenarios, probes, "9/9 that tested nothing" test of the test
