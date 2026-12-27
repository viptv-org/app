#!/usr/bin/env bash
# Exits 0 when the iOS simulator job must run its iPad capture, 1 when it can skip it.
# Usage: ios-shell-changed.sh <event name>   (run from anywhere inside the checkout)
set -euo pipefail

paths=(iosApp composeApp/src/iosMain composeApp/src/commonMain/kotlin/org/viptv/app/SwipeBackApp.kt tools/build_ios_app.sh scripts/ci/ios-simulator-screenshot.sh)

if [[ "${1:-}" == workflow_dispatch ]]; then
  exit 0
fi
# A pull request checks out GitHub's merge commit and a push to edge a merge commit:
# HEAD^1 is the base either way, even after the base has moved on.
if ! git rev-parse --verify --quiet 'HEAD^1^{commit}' >/dev/null; then
  exit 0
fi
if git diff --quiet 'HEAD^1' HEAD -- "${paths[@]}"; then
  exit 1
fi
exit 0