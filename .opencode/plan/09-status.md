# 09 Status (updated 2026-12-12)

Branch `rewrite` (from `main`; `kamal-legacy` tags the old app). Nothing pushed yet.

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
