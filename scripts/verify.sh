#!/usr/bin/env bash
# Local stand-in for CI (GitHub Actions can be unavailable). Usage: scripts/verify.sh [agent|full]
#   agent (default): JVM tests + scripted eval gate. Fast, no Android SDK needed.
#   full: also unit tests, lint and a debug APK for the app (needs ANDROID_HOME).
set -euo pipefail
cd "$(dirname "$0")/.."
G=(./gradlew --no-daemon -Dorg.gradle.jvmargs="-Xmx1g -XX:MaxMetaspaceSize=384m")
case "${1:-agent}" in
  agent) "${G[@]}" :agent:test :runner:test :evals:test :evals:run ;;
  full)  "${G[@]}" -Pkotlin.daemon.jvmargs=-Xmx768m :agent:test :runner:test :evals:test :evals:run testDebugUnitTest lintDebug assembleDebug ;;
  *) echo "usage: $0 [agent|full]" >&2; exit 2 ;;
esac
