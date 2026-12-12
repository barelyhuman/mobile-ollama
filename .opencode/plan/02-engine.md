# 02 Inference engine (llama.cpp)

## Interface (sketch)
Old code already has a 3-line `ModelClient` seam (agent/ModelClient.kt); the new interface generalises it.
```kotlin
interface InferenceEngine {
    suspend fun load(model: LoadedModel, params: LoadParams)   // path, nCtx, threads, mmproj?
    fun generate(messages: List<ChatMessage>, params: SamplingParams): Flow<EngineEvent> // Token, Thinking, ToolCall, Stats, Done
    suspend fun unload()
    val info: EngineInfo   // backend name, tokens/s, memory
}
```
- Typed `EngineException` (replaces IOException handling in the old loop).
- Cancellation: atomic abort flag checked in the token callback so the decode loop exits promptly. (Old OkHttp code used `job.invokeOnCompletion { call.cancel() }` because blocked reads ignore coroutine cancellation; same idea.)

## Native build
- [ ] NDK + CMake in `engine` module, pinned NDK version; llama.cpp as pinned submodule or vendored source.
- [ ] arm64-v8a only (`abiFilters`). Flags: NEON, dotprod, i8mm where supported (check Cortex-A725 features at runtime).
- [ ] Threads: tune for 1+3+4 core layout.
- [ ] 16 KB page-size alignment for new NDK targets; verify `.so` files are in the APK (like the old runner-asset check).
- [ ] R8 keep rules for JNI classes; minify ON for release.
- [ ] CI: install NDK, cache `.cxx`/ccache (downloads can be rate-limited, as happened with Robolectric).

## Native crash handling
- Java UncaughtExceptionHandler does not see SIGSEGV/OOM kills. Add a "last run did not exit cleanly" marker file written at start, cleared on clean exit; show it on next launch with the last engine log.

## Spike acceptance (first commits)
- [ ] Load a GGUF from app files dir, stream tokens to a debug screen.
- [ ] Report tokens/s (prefill + decode), peak RSS, load time, for 1-2 models (e.g. ~4B Q4_K_M).
- [ ] Go/no-go: if decode is unusably slow, evaluate Vulkan/OpenCL backends or LiteRT-LM before continuing.
- [ ] Check whether linking llama.cpp `common` (Jinja chat templates + tool-call parsing) is practical via thin JNI; if so, the template/parser work below shrinks.

## Templates and tools (assistant PR)
- GGUF carries a Jinja chat template (`tokenizer.chat_template`): render it, with stop tokens and roles per family.
- Keep stored transcript template-independent; apply the template only at generation time.
- Parse tool calls and `<think>` blocks per family. Old `TextToolCalls` handles `<tool_call>`, fenced JSON and bare JSON only; add Hermes/Qwen unclosed tags, Llama 3 `<|python_tag|>`, Mistral `[TOOL_CALLS]`, Gemma `tool_code`, multiple objects per reply, and streaming-aware detection so raw call JSON is not shown as chat text.
- Optional: grammar / JSON-schema constrained decoding for weak models.

## Memory and lifecycle
- Load/unload on demand; one model loaded at a time; mmap; KV cache sized from the context setting.
- Token-based context budget (real tokenizer), and prefer keeping a KV prefix to avoid costly re-prefill on a phone.
- Foreground service while generating so Android does not kill the process (the old app never built this; it is the central lifecycle gap).
- Thermal and battery guard (PowerManager thermal status).

## DECISION: own engine layer, llama.kt as inspiration (not a dependency)
We write our own `engine` module (JNI over llama.cpp + its `common` chat/jinja code). `tensai-app/llama.kt` is a design reference only: read its source, borrow ideas, and if any code is copied keep its Apache-2.0 notice. Reasons: project is very young (no releases, single maintainer), submodule + symbol-rewriting bootstrap is more machinery than we need, and we want full control of the API and build.

### Ideas to borrow from llama.kt (verify against its source while implementing)
- API shape: `load` / `formatChat` / `formatChatWithTools` / `completion` / `interrupt` / `resetInterrupt` / `saveSession` / `loadSession` / `kvUsed` / `readMetadata` / `free`. Our `InferenceEngine` interface should expose the same capabilities as a coroutine/Flow API.
- Tools: `ToolDefinition` (name, description, JSON-schema string), `ToolCall(id, name, argumentsJson)`, `ToolChoice` (auto / none / required), assistant messages carrying tool calls + role "tool" replies; render tools through the template; a template that cannot render tools degrades to a prompt without them instead of failing.
- Constrained tool calls: lazy grammar built from the offered tools' schemas, applied only once the model opens a tool call (`constrainToolCalls`).
- Streaming parse: parser derived from the model's template (llama.cpp chat parser) yielding cumulative content / reasoning / tool-call names; always keep a raw-text fallback because it can fail to fire.
- Cancellation: sticky interrupt flag, reset before each call, ggml abort callback checked per graph node so a long prefill can be cancelled (upstream patch 0002 in llama.kt).
- KV handling: reuse the common prefix of the cached prompt between turns (only decode the new suffix); keep cache up to the divergence point when a reasoning block is removed; verify K-shift succeeded or re-prefill; save/restore sessions (same model + ctx params), noting a model reload wipes the cache.
- Streaming robustness: hold back partial UTF-8 sequences until complete; batch tokens across the JNI boundary instead of one call per token (JNI string handling is a known cost).
- Security: tokenize user message text without special-token parsing so a message containing turn markers cannot forge turns; never log prompt text or token ids (logs reach logcat in release builds).
- Perf: pin threads to big cores via `cpuinfo_max_freq` (measured up to 6x faster than auto-detect on big.LITTLE); per-architecture backend table (CPU vs Vulkan: Gemma 3n/4 and Phi-4-mini favoured Vulkan on Mali, dense models favoured CPU); KV q8_0 trade-offs (needs flash attention); no partial GPU offload on UMA.
- Load: progress/stage callback (weights / context / warmup) with abort; `readMetadata` from the GGUF header (arch, quant, params, trained context, template, supportsThinking, hasToolUseTemplate) for the model library and fit filter.
- Diagnostics: forward native llama.cpp/ggml logs (including `GGML_ABORT`) to logcat/AppLog.
- Build: arm64-v8a only; NDK r27+ and JDK 21 (our toolchain must move off JDK 17); pin llama.cpp to a specific tag/commit and bump deliberately (API breaks are frequent). We do not need llama.rn's `ggml_`->`lm_ggml_` symbol rewrite unless we link multiple ggml copies.

### What we build ourselves (scope)
- `engine/src/main/cpp`: thin C++ wrapper over llama.cpp C API + `common` (chat templates, jinja, chat parser, grammar from JSON schema); pinned as a submodule or vendored subtree.
- `engine/src/main/kotlin`: `LlamaEngine` (JNI), `InferenceEngine` interface, Flow adapter, typed `EngineException`, tool/message types, GGUF metadata reader.
- Tests: JVM tests for the Flow adapter and cancellation semantics against a fake native layer; on-device instrumented tests for load/generate/interrupt/session.

## Existing implementations (researched 2026-12-12)
(Reference material; llama.kt is inspiration only, see decision above.)

### tensai-app/llama.kt (best match) - https://github.com/tensai-app/llama.kt
- Kotlin/Android JNI binding for llama.cpp, Apache-2.0 (vendors llama.rn MIT + llama.cpp MIT). arm64-v8a only, minSdk 29, NDK r27+, JDK 21.
- Chat templates: `chat()` / `formatChat()` apply the GGUF's own Jinja template via llama.cpp `common` (jinja/, chat.cpp, chat-auto-parser). `enableThinking` toggle.
- Tools (verified in source): `ToolDefinition`, `ToolCall`, `ToolChoice`, `ChatMessage` with `toolCalls` + role "tool" replay, `formatChatWithTools()`, `SamplingParams.constrainToolCalls` (lazy grammar from tool schemas), `ChatParseCallback` returning content / reasoning / tool-call names parsed by llama.cpp's template-derived parser.
- Also: `interrupt()` (sticky, mid-prefill cancel patch), `saveSession`/`loadSession`, KV prefix reuse across turns, `kvUsed()`, `readMetadata()` (GGUF header: arch, quant, params, ctx length, template, supportsThinking), big-core thread pinning, Vulkan + OpenCL backends, native logs to logcat, input-text special-token forging fix.
- Measured (Dimensity 900, 2 big cores, CPU): Qwen2.5-0.5B 15 tok/s, Qwen3-1.7B 5.9, Llama-3.2-3B 3.9, Phi-4-mini 1.7 (Vulkan 2.3), Gemma-4-E2B unusable on CPU but 2.1 on Vulkan, 7B Q4 0.2 (memory thrash). Practical ceiling on 8 GB class: ~4B Q4. Edge 70 Pro (8x A725, newer SoC) should be faster; must be measured, not extrapolated.
- Gaps / risks: very young (repo created 2026-07, 2 stars, 117 commits, no releases, no Maven artifact; submodule + `scripts/bootstrap.sh` install, which rewrites `ggml_` symbols and pins llama.rn + llama.cpp revisions together); single maintainer; multimodal (`mtmd`) vendored but not exposed in the Kotlin API yet; CPU per-feature dispatch (i8mm/SVE) planned, currently one conservative variant; README numbers are from one older device.
- Integration options: (a) git submodule as `:llama-kt` module (supported path); (b) fork into our repo and own it; (c) fall back to llama.rn's native `cpp/` (MIT, most featureful: tool calling, multimodal, parallel slots, embeddings, rerank, TTS) with our own thin JNI.

### Other options looked at
- `llama.rn` (mybigday, MIT): React Native binding; the native engine behind llama.kt and several apps (PocketPal AI, ChatterUI, Maid, Off Grid). Reference for features, not usable directly from Kotlin.
- llama.cpp `examples/llama.android` (official): minimal sample (app/ + lib/); good build reference, no tool calling or session handling.
- SmolChat-Android `smollm` module (shubham0204, Apache-2.0): llama.cpp JNI + Kotlin `SmolLM`, uses `llama_chat_apply_template` (plain templates, no tool-call parsing seen). Good reference app; not a drop-in for tools.
- `llmedge` (Kotlin library wrapping llama.cpp + stable-diffusion.cpp, mentioned on r/androiddev): not inspected (page blocked); check before dismissing.
- No mainstream Maven-published Android GGUF wrapper exists, per searches; most native apps vendor or fork.

### Spike plan (own engine, informed by llama.kt)
- [ ] Pin a llama.cpp release; build libllama + `common` for arm64 with NDK r27+ in CI (bump JDK to 21 where required).
- [ ] Minimal JNI: load, tokenize, `formatChatWithTools`, completion with token callback, interrupt, free.
- [ ] Load a ~4B Q4_K_M GGUF on the Edge 70 Pro: record pp/tg tok/s for CPU vs Vulkan, RSS, load time, thermals after 5 min.
- [ ] Test tool-call formatting and parsing with 2-3 families (Qwen3, Gemma, Llama 3.x): does a tool call parse and round-trip?
- [ ] Test cancel during prefill and decode; session save/restore after process kill.
- [ ] Compare our numbers against llama.kt's published ones as a sanity check (different device, so only roughly).
- [ ] Go/no-go: if llama.cpp `common` is too heavy or unstable through JNI, fall back to our own template rendering for a few families.

## Alternative engines (optional, later)
- LiteRT-LM / MediaPipe LLM (GPU/NPU delegates; `.task`/`.litertlm` models), MLC LLM (precompiled models), remote Ollama URL. All behind `InferenceEngine`.
