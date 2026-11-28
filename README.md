# Mobile Ollama

Android chat client for Ollama servers: Ollama Cloud now, self-hosted remote servers and
on-demand rented GPUs later.

## Status

- [x] Ollama Cloud: API key, model list, streaming chat
- [ ] Custom remote servers (LAN / tailnet / reverse proxy)
- [ ] Rented GPU backends (RunPod, Vast.ai) with idle shutdown

## Ollama Cloud

1. Create a key at <https://ollama.com/settings/keys>.
2. Paste it on the connect screen. It's encrypted with an Android Keystore key and only
   ever sent to `https://ollama.com` as `Authorization: Bearer <key>`.

## Building

Requires JDK 17 and the Android SDK (or just open the project in Android Studio).

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

CI runs the same on every push and PR; each run uploads the debug APK as an artifact you can
download and sideload.
