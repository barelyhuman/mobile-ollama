# 03 Models from Hugging Face

## Discovery
- Hub API: `GET https://huggingface.co/api/models?filter=gguf&sort=downloads&search=<q>&limit=N`.
- Files: `GET /api/models/{id}/tree/main` -> names, sizes, LFS sha256.
- Download: `GET /{id}/resolve/main/{file}` with `Range` for resume.
- Optional HF token (gated models) stored with `SecretStore`; sent only to huggingface.co. Redact `hf_[A-Za-z0-9]{20,}` in `AppLog`.
- No official Kotlin SDK: use OkHttp + kotlinx.serialization.

## Fit-to-device
- Read RAM via `ActivityManager.MemoryInfo`; estimate need = file size + KV cache + headroom.
- Recommend a quant (default Q4_K_M); hide or grey out files that will not fit.
- Show: params, quant, size, capability hints (vision needs mmproj, tools, thinking).
- Reuse idea from grok-local `ModelCatalog`: parse size tags to billions of params (`paramsBillions`), fit filter.

## Downloads
- [ ] Foreground service / WorkManager; resumable; progress notification; pause/cancel.
- [ ] Retry with exponential backoff on 429/5xx/connect errors, only before bytes have streamed (pattern from old `OllamaModelClient`).
- [ ] Verify SHA-256 against the LFS oid; write to `.part` then rename atomically.
- [ ] Record of partial files (lesson from the old orphan stores: remember half-finished resources).
- [ ] Storage in app-private files dir; check free space first.
- [ ] Multi-file models (GGUF + mmproj) handled as one install.

## Library
- Installed models list (name, size, quant, last used), delete, set default.
- Persist metadata (JSON or Room); re-scan on start; handle files deleted outside the app.

## Tests
- Recorded Hub JSON fixtures; MockWebServer for download, resume, hash mismatch, disk full, 401/403 gated.
