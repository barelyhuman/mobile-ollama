# Kamal

Kamal (कमल) is Hindi for lotus. A private assistant that runs entirely on your Android phone: chat, web search, notes it keeps
about you, and models you download yourself. No account, no server, no API key.

Formerly "Mobile Ollama" and, until the rewrite, a coding agent that talked to Ollama servers. That version lives on as the
[`kamal-legacy`](https://github.com/barelyhuman/mobile-ollama/tree/kamal-legacy) tag.

## What it does

- **Runs open models on the phone.** Any GGUF model from Hugging Face, through [llama.cpp](https://github.com/ggml-org/llama.cpp)
  built into the app (arm64 only). The model's own chat template is used, so most chat and reasoning models just work.
- **Uses the GPU when it can.** On a Snapdragon phone the Adreno GPU runs the model through llama.cpp's OpenCL backend (Settings: "Use the GPU"). If it cannot load there it falls back to the CPU, and if it ever takes the app down it turns itself off.
- **Finds and downloads models in the app.** Search Hugging Face, see each file's size and quantization and whether it fits
  your phone's RAM, download with progress. Downloads resume and are checked against Hugging Face's SHA-256 before use.
- **Web search and reading pages** with no key (DuckDuckGo's plain page). Addresses on the phone or its local network are
  refused, so a web page cannot steer the model into probing your router.
- **Remembers things you ask it to**, per thread, in notes you can read and clear.
- **Threads** with their own conversation and notes; replies keep going if you leave the chat.
- **Closing the app kills it.** Swiping Kamal away from recent apps, or closing it, ends the process, so a model that is too
  heavy for the phone cannot keep running in the background. Replies in progress are recorded as stopped; downloads resume.
- Everything stays on the phone except the searches and downloads you trigger. Cleartext traffic is off.

## Install

Releases are on the GitHub releases page and are signed with one key, so every build updates the last.
With [Obtainium](https://obtainium.imranr.dev/): add this repository's URL; the APK is `kamal-v<version>.apk`. Pre-releases
(`-beta.N`) show up only with "include prereleases" on.

Android 8+ on a 64-bit ARM phone. A 4B-parameter model in 4-bit quantization (about 2.5 GB) is a good fit for 8 GB of RAM.

## Status

- [x] Local inference, chat templates and tool calls (llama.cpp `common`), stop mid-reply
- [x] Hugging Face search, fit-to-RAM hints, resumable verified downloads, model library
- [x] Threads, notes, web search and fetch, settings (context, temperature, threads, persona, token)
- [ ] Downloads and replies continuing in a foreground service when the app is in the background
- [ ] Image input (vision models), voice, document Q&A
- [ ] Rendering Markdown in replies

Deliberately not done yet, to keep the first version simple: no caching of any kind (the model is loaded for each reply and the
prompt is re-read every turn; the Hugging Face catalog is fetched fresh), no KV reuse between replies. See `.opencode/plan/`.

## Building

Needs JDK 17, the Android SDK with **NDK 27.2.12479018** and **CMake 3.22.1** (`sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`),
and the llama.cpp submodule:

```sh
git clone --recurse-submodules <this repo>   # or: git submodule update --init
./gradlew testDebugUnitTest lintDebug assembleDebug
```

The first build compiles llama.cpp and takes several minutes. `assembleDebug` is signed with a fixed debug key so builds install
over each other. Releases: see [docs/RELEASE.md](docs/RELEASE.md).

Quick checks without the Android SDK: `./gradlew :assistant:test :models:test` (set `NO_ANDROID=1`).

### Layout

| Module | What |
|---|---|
| `app` | Compose UI, view model, settings, secrets (Android Keystore), crash and log capture |
| `engine` | `LlamaEngine` / `LlamaModelClient` and the C++ glue over llama.cpp (`src/main/cpp`, pinned in `third_party/llama.cpp`) |
| `assistant` | The agent loop, tool validation, memory, web tools, thread store (plain Kotlin/JVM) |
| `models` | Hugging Face client, downloader, local model store (plain Kotlin/JVM) |

Design language: [DESIGN.md](DESIGN.md).
