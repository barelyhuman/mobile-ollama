# 09 Status (updated 2026-12-13)

Branch `rewrite`, PR #24 open. Released as `-bot.N` pre-releases (GitHub + Obtainium); `0.2.0-bot.5` is the newest.
`kamal-legacy` tags the old app.

## Done
- Reset: runner, bootstrap, evals, remote tooling and docs removed; `agent` became `assistant`.
- `assistant` (JVM): agent loop with cancellation, tool validation, memory tools, web_search/web_fetch (no key; private/local addresses refused; redirects checked), thread store (JSONL), persona prompt. 71 tests.
- `models` (JVM): Hugging Face search + GGUF file listing, resumable downloads with Range, SHA-256 check, free-space check, token only to the Hub host, model store, RAM fit. 11 tests.
- `engine`: C++ over llama.cpp v1.1.1 (pinned submodule) using `common_chat_session` (template, tools, thinking, parsing); JNI with UTF-8 byte arrays; per-CPU ggml backends chosen at run time; interrupt; Kotlin `LlamaEngine`/`LlamaModelClient` (cancel via watcher). Verified on a host build with Qwen3-0.6B: reply, tool call, thinking, emoji. 5 Kotlin tests.
- `app`: threads list, chat, settings, models screen (installed, HF search, files + fit + progress), model sheet, one-line tool rows, crash/log tools. 57 tests (incl. 13 view-model tests).
- APK: arm64 only, native libs extracted at install (needed for backend discovery), 14 native libs, lint clean.
- CI: android.yml (submodules, NDK/CMake install, tests, lint, APK content check, no caches); release.yml (fixed versionCode scheme).
- Simplicity rule honoured: no caching anywhere (model loaded per reply, prompt re-read each turn, catalog fetched fresh, no CI caches).

## Kill switch (added)
Closing the app ends the process (the one sure way to stop native inference mid-calculation and free the model's RAM at once).
`KillSwitch` (app/data): the view model registers a cleanup that marks running replies Stopped and cancels jobs, then
`Process.killProcess`. Triggers: `KillSwitchService` (`stopWithTask=false`, `onTaskRemoved`) for a swipe from recents, and
`MainActivity.onDestroy` when `isFinishing` (not on rotation). Not covered: Home button (app only backgrounded, a reply keeps
going until Android freezes or kills the process), and a stuck native call that the Stop button cannot interrupt (swipe away).
Possible follow-ups: also engage on `onTrimMemory(RUNNING_CRITICAL)`; a watchdog that offers "Force stop" if Stop takes > N s.

## GPU (added)
llama.cpp OpenCL backend for Adreno (Adreno 810 / Snapdragon 7s Gen 3 is on llama.cpp's verified list; Q4_K/Q6_K supported). Built with
the Khronos headers and a link-time stub libOpenCL.so that is NOT shipped (the phone's driver loads at run time; manifest
`uses-native-library libOpenCL.so required=false`, packaging excludes it, CI fails if it appears). `n_gpu_layers` is -1 (all) when
"Use the GPU" is on, 0 when off. A failed GPU load falls back to the CPU; `GpuGuard` marker detects a crash/OOM kill during GPU use and
turns the GPU off on the next start. The driver's compiled-kernel cache is pointed at the app cache dir (deliberate exception to the
no-caching rule: kernels would otherwise be recompiled on every model load). Unverified on a real Adreno: speed, RAM (GPU holds its own
copy of the weights), correctness of output.

## Not done / next
1. Run on the Edge 70 Pro: tokens/s, load time, memory, thermals; try a 4B Q4 model. (Cannot be measured on the build VM.)
2. Show Think reasoning (engine already returns `reasoning`; `LlamaModelClient` drops it) and add a Think toggle in Settings/chat.
3. Markdown rendering in replies; scroll-follow only while at bottom; throttle streaming updates.
4. Foreground service so replies and downloads survive the app going to the background; downloads currently stop with the process (they resume from the .part file).
5. Port the old keyboard interaction tests (FakeKeyboard, rotation, click-out/click-in) to the new chat screen.
6. Release build: enable R8 with JNI keep rules, strip native libs (debug APK is 213 MB because of symbols; stripped native code is ~18 MB), verify signing key matches the CI secret.
7. Native crash marker (unclean-exit file) since the Java crash handler cannot see SIGSEGV.
8. Later: vision (mmproj), voice, document Q&A, KV reuse/sessions, GPU backends (all deliberately deferred by the simplicity rule).


## bot.5 (2026-12-13)
- Model stays loaded between replies (`EngineHolder`), KV prefix reuse in the native engine (`cached_tokens`), shorter persona and tool
  descriptions, per-thread Think, ThoughtChip, Continue link, status line (Loading/Reading/Writing), 50 ms streaming throttle, bottom
  anchored scroll + "Jump to latest", Recommended list, engine warnings in the shared log, R8 with `-dontobfuscate`, 16 KB page
  alignment (`ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES`), `check-apk.sh` gate, NDK pinned in the app module (native libs stripped: APK
  9.9 MB, was ~50 MB).

## bot.6 (2026-12-13) — from the first phone log of bot.5
The log showed three things: the backend log was not per-load (so its "offloaded 0 layers" lines belonged to an *earlier*, CPU load
and were reported under the newest load), the native log file was full of model-loading dots, and the app had been killed while
generating with the GPU on (context 16384), which the GPU guard then reported as a GPU failure.
- Native: `GGML_LOG_LEVEL_CONT` (the "." progress output) is no longer logged; the backend log is cleared at every load; the real
  number of layers llama.cpp put on the GPU is read back and exposed (`kamal_gpu_layers` → `LlamaEngine.gpuLayers`).
- App: the model line says "CPU" or "GPU, N layers" from that count, and when the GPU takes no layers the model is treated as a CPU
  load (so the guard is not armed and a later kill is not blamed on the GPU).
- Memory: context is capped at 8192 (a 4B model at 16384 needs ~2.4 GB for the KV cache alone) and automatic threads are one fewer
  than the fast cores (2-3), so the screen keeps a core while the model writes.
- Tests: engine/app suites green (engine 11, app 127), including "a GPU load that took no layers is not treated as one".

## Open
- Is the GPU actually offloading for a hybrid model (Granite 4.0 H is 36 Mamba + 4 attention layers)? The next phone log answers it
  (`GPU, N layers`, tok/s). If OpenCL is slower than the CPU there, the setting must stay off for those models.
- Hybrid models (Granite 4.0 H, LFM2, Qwen3.5) still re-read the prompt: no state checkpoints.
- Unverified on a phone: thread pinning, per-load backend lines, engine log capture.

## bot.7 (2026-12-13) — why the phone ran on the CPU
Reading the bot.5 log again answered the GPU question: the Adreno was never the problem, the app had switched it off.
- At 09:41 the model was loaded "on the GPU" (the setting was on) with context **16384**. At 09:42:20 a **new process**
  started and logged `the previous run ended while the GPU was in use; GPU turned off`: Android had killed the app while it
  was generating, the guard file was still there, and the app persisted `useGpu = false`. Every load since is CPU.
- The `offloaded 0/41 layers to GPU` line under that load was the *first* load of that process (bot.5 kept one cumulative
  backend log and showed its first 12 lines), i.e. a CPU load. bot.6's per-load log plus the layer read-back is what made
  this readable; there is still no evidence that a real GPU load ever took 0 layers.
- The stored thread count was **4**, the old default = every fast core on this phone, so bot.6's new automatic rule
  (fast cores − 1) never applied.

Changes:
- Settings says what the threads number means here ("Automatic (3 on this phone): one fewer than the 4 fast cores…") and
  warns when the number is every fast core ("scrolling can stutter while the model writes"). `CpuInfo` reads the same
  cpufreq files as the native thread pool (80% of the top clock), never throws, and is unit tested.
- The GPU switch explains itself when the app turned it off (`AppSettings.gpuTurnedOff`): "The app was stopped while using
  the GPU, so it turned this off. Turn it on to try again." The flag is cleared by the next save.
- The model line in the log now says *why* it is on the CPU: `CPU, GPU off`, `CPU, the GPU was turned off after a stop`, or
  `CPU, the GPU took no layers`.
- Tests: app 130 (2 new on the guard note, 5 on CpuInfo), engine 11, all green.

Open: with the GPU switched back on, is `GPU, N layers` reported for a hybrid (Granite 4.0 H) and for a plain transformer
(Qwen3-4B)? tok/s for both decides whether hybrid models should stay on the CPU.

## bot.8: Mamba models stay on the CPU, the model survives backgrounding

- The bot.7 log showed the first real GPU load (41/41 layers, OpenCL) was *slower* on Granite 4.0 H: 3.8 tok/s vs 5.7 on the CPU, prefill 22 vs 34 tok/s, 40 s load.
- Engine reads `general.architecture` from the GGUF header (no load) and keeps scan architectures (Mamba/Mamba2, RWKV, Granite H, Nemotron H, Jamba, Falcon-H1, Qwen3-Next/3.5, Kimi Linear, …) at `n_gpu_layers = 0`. LFM2/LFM3 (3-tap conv, parallel) keep the GPU. `kamal_recurrent` / `NativeApi.recurrent`.
- Load line: `CPU, Mamba model (the GPU is slower for it)`; guard not armed for those.
- The model is no longer dropped at TRIM_MEMORY_BACKGROUND (40), only from TRIM_MEMORY_MODERATE (60): switching apps no longer costs a reload.
- Clear log also empties `logs/engine.log` (old load dots gone).
- Tests: app 134, engine 11, green.

## bot.9: what Q4_K_M, IQ4_XS… mean

- `models/Quant.kt`: `quantLabel(fileName)` (now also TQ1_0/TQ2_0, MXFP4), `quantInfo(label)` → bits, one-line meaning, verdict (Recommended: Q4_K_M/Q4_K_S/IQ4_XS/IQ4_NL; Avoid: ≤2-bit, ternary, F16/BF16/F32), `QUANT_GLOSSARY`.
- Models screen: each file in a repository gets a meaning line ("4-bit, medium · the usual pick: close to full quality"); installed and recommended rows show "Q4_K_M: 4-bit, medium"; a "What do Q4_K_M, IQ4_XS… mean?" button (top of a repository's files, and above the search) opens a dialog with the key.
- Tests: app 135, engine 11, models 27, green.

## bot.10: speed on the row, and picks ordered by it

- Measured: Qwen3 4B Q4_K_M (2.5 GB) writes at 5 tok/s on the Edge 70 Fusion = 12.5 GB/s of memory read, which is the phone's ceiling. Decode reads the whole file per token, so no CPU tuning beats it; only a smaller file or a working GPU does.
- `models/Speed.kt`: `estimatedTokensPerSecond(size)` from 11 GB/s (slightly under the measured 12.5, so not optimistic), `speedNote()` → "about 9 tok/s" / "about 4 tok/s, slow" / "…, too slow to read".
- Shown on suggested picks, installed models, repository files, and the "Start with …" banner.
- `recommendedFor` now leads with Qwen3 1.7B (≈9 tok/s) on every tier from 5 GB up; the 4B stays in the list with its speed shown. 10 GB+ keeps Granite Tiny last.
- Tests: app 135, engine 11, models 31, green.

## bot.11: the GPU turns itself off when it measures slower

- Log evidence (Qwen3 4B, 8192 ctx, Adreno 810): CPU 4.6–4.9 tok/s (2.4 GB × 4.9 ≈ 11.8 GB/s, the memory's ceiling), GPU 3.8–3.9 tok/s (≈ 9.1 GB/s) and prefill no better (23 vs 24 tok/s); load 8.7 s → 39.9 s. CPU_REPACK was in use on the CPU run, i.e. the CPU path is already the fast one.
- `data/GpuSpeedStore.kt`: best tok/s per model and per device, in `gpu-speed.txt`.
- `AppViewModel.noteSpeed`: on a GPU run, compare best GPU against best CPU for the same file; if the GPU is < 90 % of the CPU, log why, switch `useGpu` off, store `gpuTurnedOffNote` (shown under the GPU switch), unload.
- Settings copy no longer promises the GPU is faster; says it can help with long prompts and that the app turns it off when it measures otherwise.
- Tests: app 141, engine 11, models 31, green.
