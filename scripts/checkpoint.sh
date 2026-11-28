#!/usr/bin/env bash
# Verify, then commit and push the current work so there is always a known-good point to return to.
# Usage: scripts/checkpoint.sh "message" [agent|full]      (set SKIP_VERIFY=1 to commit unverified work)
set -euo pipefail
cd "$(dirname "$0")/.."
msg="${1:?usage: $0 \"commit message\" [agent|full]}"
[ -n "$(git status --porcelain)" ] || { echo "nothing to commit"; exit 0; }
if [ -z "${SKIP_VERIFY:-}" ]; then scripts/verify.sh "${2:-agent}"; else msg="WIP (unverified): $msg"; fi
git add -A
git commit -q -m "$msg" -m "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
git push -q -u origin "$(git branch --show-current)"
git log --oneline -1
