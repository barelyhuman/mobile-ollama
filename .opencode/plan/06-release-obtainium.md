# 06 Release via GitHub + Obtainium

## Requirements
- Same signing key across versions (existing release keystore); never the debug key (release tasks already fail without signing secrets).
- `versionCode` always increases; tag `v<version>` equals `versionName`.
- One stable asset name pattern: `kamal-v<version>.apk` (Obtainium APK filter stays valid).
- arm64-only APK. Pre-releases use a `-suffix` (Obtainium needs "include prereleases" to see them).
- Release notes in the GitHub release body (Obtainium shows them).

## Known defect to fix
- Current scheme: `versionCode = major*1000000 + minor*1000 + patch`, suffix ignored, so all `0.1.0-beta.0..10` share versionCode 1000. Android/Obtainium may not treat same-code builds as updates.
- Fix: encode the pre-release number into the code (e.g. add a 2-digit beta/rc field), or use a monotonic counter (CI run number). Keep minor/patch < 1000. Update docs/RELEASE.md.
- Also: release is built from whatever branch the dispatch runs on; consider restricting to `main`.

## Keep
- `release.yml` flow (workflow_dispatch with version input, semver validation, tag-free check, `gh release create`), secrets `KAMAL_KEYSTORE_BASE64`, `KAMAL_STORE_PASSWORD`, version properties `KAMAL_VERSION_CODE/NAME`, `scripts/make-keystore.sh`, `verify.sh` / `checkpoint.sh` (update task lists).
- Robolectric cache + Google Maven mirror in CI (Maven Central 429 failed all UI tests once).

## Change
- Rewrite `android.yml`: drop `:agent/:runner/:bootstrap/:evals`, `bootstrap-e2e`, and the runner-asset check; add NDK + native build with caching; unit tests, lint, debug build, verify `lib/arm64-v8a/*.so` is in the APK, upload APK artifact.
- Turn on R8 for release with JNI keep rules.
- Bump AGP (8.7.3), Kotlin (2.1.0), Compose BOM (2024.12.01), compileSdk/targetSdk (35); Robolectric caps emulated SDK (tests pin sdk 34). Do bumps in their own commit and re-run contrast + Robolectric tests.
- Optional: `.sha256` file per asset, release-notes template.

## Checklist
- [ ] Verify the real release keystore matches `~/.kamal/kamal.jks` / the CI secret before relying on it (not checked).
- [ ] Test an update install over the previous legacy build on a device (same key + app ID).
- [ ] Add Obtainium instructions to the README (repo URL, APK filter, prerelease toggle).
