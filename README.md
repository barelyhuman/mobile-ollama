# Kamal

Kamal (कमल) is Hindi for lotus. Formerly "Mobile Ollama".

Android chat client for Ollama servers: Ollama Cloud now, self-hosted remote servers and
on-demand rented GPUs later.

## Status

- [x] Ollama Cloud: API key, model list, streaming chat
- [x] Agent loop with tool calling: read/list/grep/write/edit files in a sandboxed workspace, `web_search` / `web_fetch` via Ollama Cloud (with approval; taint after web content), approval before other writes and shell (or "Always allow" in Settings, which still asks again after web results); no step limit; runs on a machine go on even if the app is closed
- [x] Eval harness: scripted regression gate + live model runs ([docs/EVALS.md](docs/EVALS.md))
- [x] Threads: each has its own conversation, notes and files; chats persist; cog opens Settings (server, key, model, context)
- [x] Remote workspaces: create a DigitalOcean machine from an API token, or set up your own server over SSH once, then run commands, tests and git on it over HTTPS ([docs/REMOTE.md](docs/REMOTE.md))
- [ ] Background phone runs and notifications, context summarization (see [docs/BACKLOG.md](docs/BACKLOG.md))
- [ ] Custom remote servers (LAN / tailnet / reverse proxy)
- [ ] Rented GPU backends (RunPod, Vast.ai) with idle shutdown

## Ollama Cloud

1. Create a key at <https://ollama.com/settings/keys>.
2. Paste it in Settings (the cog on the thread list). It's encrypted with an Android Keystore key and only
   ever sent to `https://ollama.com` as `Authorization: Bearer <key>` (chat and web search/fetch).

### Web search

`web_search` and `web_fetch` call Ollama's hosted APIs at `https://ollama.com/api/web_search` and
`/api/web_fetch` using the same key. They are not read-only: each call shows the query or URL in the
approval card before the request runs. After web content enters the transcript, **taint tracking** turns
"Always allow" off for further writes, shell commands, and web calls until you approve each one (reads
like `read_file` still run without asking). The key is never sent to URLs the model names; only Ollama's
servers perform the fetch.

## Building

Requires JDK 17 and the Android SDK (or just open the project in Android Studio).

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Quick checks without the Android SDK: `scripts/verify.sh` (agent tests + scripted evals).
`scripts/checkpoint.sh "message"` verifies, commits and pushes.

CI runs the same on every push and PR; each run uploads the debug APK as an artifact you can
download and sideload.
