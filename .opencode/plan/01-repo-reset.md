# 01 Repo reset

## Before touching anything
- [ ] Commit or discard the WIP on branch `grok-local` (Ollama catalog, OllamaAdmin, new defaults). Not needed by the rewrite except as reference. Note `AgentLoopTest` "context budget follows the context window setting" fails there because the default context changed from 16k to 8k.
- [ ] Tag `kamal-legacy` on current `main` and push the tag.
- [ ] Create branch `rewrite` from `main`.

## Commit order (single PR)
1. Engine spike: `engine` module, llama.cpp arm64 build, debug screen that loads a GGUF and shows tokens/s + memory.
2. Reset: delete old modules and code (below), rewrite README and CI.
3. Skeleton: `app`, `engine`, `models` modules; theme + navigation ported.
4. Hugging Face manager (see 03).
5. Tests + CI native-build cache.

## Delete
- Modules: `agent`, `runner`, `bootstrap`, `evals`.
- App code: remote/DO/boxd/SSH setup screens, `Backend.kt`, orphan stores, `RemoteEnvironmentStore`, tool/approval UI, old `AppViewModel` (port the skeleton, see 07).
- Agent files: `FileTools`, `Workspace`, `RunCommand`, `RemoteToolbox`, `RemoteRuns`, `RunProtocol`, `PinnedTls`, `OllamaWeb`/`WebTools`, `ModelCatalog`/`OllamaAdmin` (grok-local WIP).
- Docs: REMOTE.md, BACKLOG.md items about DO/machines, DESIGN.md sections 10+ (historical).
- CI steps that reference deleted modules, `bootstrap-e2e`, or the `runner-dist.bin` asset check.

## Keep
- Gradle wrapper, version catalog (bump versions), `debug.keystore`, signing config, release workflow.
- Application ID `com.barelyhuman.kamal` and the existing release keystore (changing either breaks updates).
- Docs worth keeping: EVALS.md and HARNESS_LOOP.md (methodology; rewrite results), RELEASE.md (fix versionCode text).

## Module layout
- `app`: UI, navigation, ViewModels, thread store.
- `engine`: `InferenceEngine` interface, llama.cpp JNI wrapper, CMake build.
- `models`: Hugging Face client, downloader, local model store.
- `assistant` (later PR): chat templates, tool loop (from old AgentLoop), memory.
- `evals` (later PR): rebuilt for chat/tool scenarios against the on-device engine.
