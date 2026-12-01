# Beta builds

Beta builds use the `beta` build type: release-like, version name suffixed `-beta`, signed with a private beta key
(not the public debug key), so testers can update in place.

## One-time setup
1. `scripts/make-beta-keystore.sh` creates `~/.kamal/kamal-beta.jks`. Back it up; never commit it.
2. Add `KAMAL_BETA_STORE_FILE`, `KAMAL_BETA_STORE_PASSWORD` (and optionally `KAMAL_BETA_KEY_ALIAS`,
   `KAMAL_BETA_KEY_PASSWORD`) to `~/.gradle/gradle.properties` or the environment.
3. `./gradlew assembleBeta` → `app/build/outputs/apk/beta/`.

If the key is not configured, `assembleBeta` fails with a message; it never falls back to the debug key.

## CI
`.github/workflows/beta.yml` (manual run) builds and uploads a signed beta APK. It needs the repo secrets
`KAMAL_BETA_KEYSTORE_BASE64` and `KAMAL_BETA_STORE_PASSWORD`.
