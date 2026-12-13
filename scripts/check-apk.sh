#!/usr/bin/env bash
# Checks the packaged native libraries of an APK: engine libs present, no OpenCL stub, no other ABIs,
# and every arm64 library has LOAD segments aligned to at least 16 KB (needed on Android 15 16 KB-page devices).
# Usage: scripts/check-apk.sh path/to.apk
set -euo pipefail
apk=${1:?usage: check-apk.sh app.apk}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
readelf="$sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
# A missing tool must fail the check, never let it pass without looking (a process substitution hides the error).
[[ -n $sdk && -x $readelf ]] || { echo "llvm-readelf not found: set ANDROID_HOME (looked for $readelf)"; exit 1; }
listing=$(unzip -l "$apk")
for lib in libkamal_engine.so libllama.so libllama-common.so libggml-opencl.so; do
  grep -q "lib/arm64-v8a/$lib" <<<"$listing" || { echo "missing $lib"; exit 1; }
done
grep -qE "lib/arm64-v8a/libggml-cpu-.*\.so" <<<"$listing" || { echo "missing libggml-cpu-*.so"; exit 1; }
# Only a link-time stub: shipping it would shadow the phone's own OpenCL driver and break the GPU path.
if grep -q "libOpenCL.so" <<<"$listing"; then echo "libOpenCL.so must not be in the APK"; exit 1; fi
if grep -qE "lib/(armeabi-v7a|x86|x86_64)/" <<<"$listing"; then echo "unexpected ABI in the APK"; exit 1; fi
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
unzip -q "$apk" 'lib/arm64-v8a/*.so' -d "$tmp"
bad=0
checked=0
for so in "$tmp"/lib/arm64-v8a/*.so; do
  aligns=$("$readelf" -lW "$so" | awk '$1=="LOAD" {print $NF}')
  [[ -n $aligns ]] || { echo "$(basename "$so"): no LOAD segments read"; exit 1; }
  checked=$((checked + 1))
  while read -r align; do
    if (( align < 0x4000 )); then echo "$(basename "$so"): LOAD alignment $align < 0x4000"; bad=1; fi
  done <<<"$aligns"
done
(( bad == 0 )) || exit 1
echo "APK native libraries OK ($checked libs, 16 KB aligned)"
