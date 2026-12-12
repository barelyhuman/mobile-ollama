# Releasing

Releases are the `release` build type, signed with one private key (not the public debug key), so every build installs
over the last one. If we ever need separate beta builds, add a second key and a `.beta` application id then.

## One-time setup
1. `scripts/make-keystore.sh` creates `~/.kamal/kamal.jks`. Back it up; never commit it.
2. For local builds, add `KAMAL_STORE_FILE` and `KAMAL_STORE_PASSWORD` (optionally `KAMAL_KEY_ALIAS`,
   `KAMAL_KEY_PASSWORD`) to `~/.gradle/gradle.properties` or the environment, then `./gradlew assembleRelease`
   → `app/build/outputs/apk/release/`. Without them `assembleRelease` fails with a message; it never uses the debug key.
3. For CI, set the repo secrets `KAMAL_KEYSTORE_BASE64` and `KAMAL_STORE_PASSWORD` (the script prints the commands).

## Releasing
Actions → Release → Run workflow, on the branch to release (normally `main`). It asks for a semver version (`0.2.0`,
or `0.2.0-beta.1` for a pre-release). The run checks the version and that the tag is free, builds the signed APK with
that version name and a matching version code, then creates tag `v<version>` and a GitHub release with
`kamal-v<version>.apk` attached (marked pre-release if the version has a `-` suffix). From a terminal:
`gh workflow run release.yml -f version=0.2.0`. The version code is `(major*10000 + minor*100 + patch)*100 + pre`, where `pre` is the number at the end of a `-beta.N` or
`-rc.N` suffix and 99 for a final release, so every release, pre-releases included, has a higher code than the last (this
matters for updates through Obtainium). Minor, patch and `pre` must stay under 100. Builds before the rewrite shared one code
per `0.1.0-beta.N`; the new scheme is higher than all of them.

CI installs the NDK and CMake itself, builds llama.cpp from the `engine/third_party/llama.cpp` submodule (checked out by the
workflow), builds only `arm64-v8a`, and uses no build caches.
