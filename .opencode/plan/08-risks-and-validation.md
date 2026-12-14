# 08 Risks and validation

## Risks
| Risk | Impact | Mitigation |
|---|---|---|
| CPU-only llama.cpp too slow on Mali phone | Core UX | Spike first; try Vulkan/OpenCL backend; LiteRT-LM engine behind the same interface |
| Chat templates + tool-call parsing for many GGUFs | Reliability | Start with a few families; per-family parsers; text fallback; scripted eval set; try llama.cpp `common` |
| Memory pressure / process kill | Crashes | mmap, one model at a time, foreground service, fit-to-RAM filter |
| Native crashes invisible to Java handler | Silent failures | Unclean-exit marker + engine log on next launch |
| Thermal throttling | Slow, hot phone | Thermal status guard, lower threads/ctx |
| Large downloads fail | Bad first run | Resumable range requests, hash verify, partial-file record, clear errors |
| Looping model drains battery | Battery | Token/wall-clock cap + Stop |
| Deleting old code before engine proven | Lost working app | `kamal-legacy` tag; spike commits come first in the PR |
| Dependency bumps break tests | Churn | Bump in own commit; re-run Robolectric + contrast tests |
| Signing key / app ID changes | Updates fail | Keep both unchanged; verify key matches |
| Shared versionCode across betas | Obtainium may not offer updates | Fix versionCode scheme before first release |
| NDK/CMake download rate limits in CI | Flaky CI | Cache NDK and build outputs |
| Writing our own JNI over llama.cpp `common` (llama.cpp API breaks often; native bugs) | Engine instability, maintenance burden | Pin llama.cpp to a tag and bump deliberately; keep the wrapper thin; borrow proven patterns from llama.kt (interrupt, KV reuse, UTF-8 holdback, special-token safety); on-device instrumented tests; `InferenceEngine` interface keeps the binding swappable (llama.kt or llama.rn sources remain fallbacks) |
| Newer models (e.g. Gemma 3n/4) slow or unusable on CPU | Model choices limited | Per-architecture backend table (CPU vs Vulkan); fit filter; show measured tok/s per model |
| Third-party chat UI lib is legacy/unmaintained or clashes with design | Rework | Time-boxed comparison; keep own composer as default; behaviour tests gate adoption |

## Validation checklist
- [ ] Spike: tokens/s, load time, RSS on the Edge 70 Pro (record model + quant)
- [ ] CI builds native code from a clean cache in reasonable time; APK contains arm64 `.so` files
- [ ] Download resume + hash verification tests pass
- [ ] Update install over the previous release works through Obtainium
- [ ] Unit + Robolectric tests pass; lint clean
- [ ] Manual: chat, stop, Think toggle, model switch, delete model, process death mid-download and mid-generation
- [ ] Evals: scripted gate 100%; live on-device runs recorded per model
