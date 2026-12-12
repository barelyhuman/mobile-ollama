# Kamal rewrite: on-device Grok-style assistant

Status: DRAFT (boilerplate). Update as decisions land.

## Goal
Rewrite Kamal (same repo, same app ID `com.barelyhuman.kamal`, same name) from a coding-agent / remote-workspace
client into a private, on-device assistant with a Grok-like feature set: chat, reasoning ("Think"), web search,
memory, image input, voice, document Q&A. Models are downloaded from Hugging Face and run in-process.

## Decisions made
- Same repo; old code is removed in the rewrite PR. Tag `kamal-legacy` on the current `main` first.
- Name stays "Kamal"; design language (DESIGN.md sections 1-9) stays.
- Engine: llama.cpp (GGUF) behind an `InferenceEngine` interface, with our own JNI layer over llama.cpp + `common` (chat templates, tool calling). `tensai-app/llama.kt` is used as inspiration/reference only, not a dependency (see 02-engine.md). Other engines are optional later.
- Model source: Hugging Face first. Direct GGUF URLs and remote Ollama are optional later.
- Distribution: GitHub releases + Obtainium. Not Play Store.
- Target device: Motorola Edge 70 Pro (Dimensity 8500 Extreme, 8/12 GB RAM, Mali-G720). CPU inference first.

## Simplicity rule (v1): no caching, simplest implementation everywhere
Decided 2026-12-12. For the whole app, v1 takes the simplest path and adds no caching layers:
- No KV-cache prefix reuse, no session save/load: re-evaluate the full prompt each turn.
- No HF catalog/response caching, no in-memory memoization of search results or file lists; fetch fresh each time.
- No thread-list caching: read from storage when needed.
- No CI build caching (Gradle/NDK/ccache/Robolectric jar). Accept slower CI; revisit only if it becomes a real problem (note: the old Robolectric cache existed because Maven Central returned 429 to CI).
- No premature optimization: no token batching across JNI, no prefill tricks, no backend auto-selection tables; CPU only, fixed sensible thread count first.
- Prefer one obvious implementation per feature; add layers only when a measured problem demands it. Items in other plan files that conflict with this (KV reuse, sessions, catalog cache, CI caches, Vulkan tables) are DEFERRED, not dropped.

## Open questions
- [ ] Spike first (engine on device before deleting) or delete first? Recommended: spike first, as the first commits of the PR.
- [ ] Direct GGUF URLs in v1?
- [ ] Bundle a default small model, or require a first-run download?
- [ ] Chat UI: time-boxed comparison of library markdown/composer vs our own (see 05-ui.md).

## Plan files
- 01-repo-reset.md
- 02-engine.md
- 03-models-huggingface.md
- 04-assistant.md
- 05-ui.md
- 06-release-obtainium.md
- 07-reuse-map.md
- 08-risks-and-validation.md

## Delivery
One PR, ordered commits (see 01-repo-reset.md). Follow-up PRs: assistant features, voice, images, RAG, optional engines.
