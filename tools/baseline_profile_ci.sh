#!/usr/bin/env bash
set -euo pipefail
mode=${1:?Pass tv or phone}
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
work=${RUNNER_TEMP:?}/baseline-profile-$mode
mkdir -p "$work/media" "$work/before" "$work/after" "$work/profile" "$work/logs"
if [[ ! -f "$work/media/segment-015.ts" ]]; then
    bash tools/qa_16k_media.sh "$work/media" 420
fi
port=${MEDIA_PORT:-18080}
python3 tools/qa_lifecycle_server.py --http --media "$work/media" --port "$port" > "$work/logs/media-server.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true' EXIT
python3 - "$port" <<'PY'
import socket, sys, time
port = int(sys.argv[1])
for _ in range(100):
    try:
        socket.create_connection(("127.0.0.1", port), 0.2).close()
        break
    except OSError:
        time.sleep(0.1)
else:
    raise SystemExit("fixture media server did not start")
PY
media_uri="http://10.0.2.2:$port/media/index.m3u8"
gradle=(scripts/ci/gradle-retry.sh ./gradlew --max-workers=2 --console=plain -Pviptv.abis=x86_64 -Pviptv.torrentRuntime=false "-Pviptv.baselineMediaUri=$media_uri")
find_benchmark_json() {
    find baselineprofile/build androidApp/build -name '*-benchmarkData.json' 2>/dev/null || true
}
if [[ "$mode" == "tv" ]]; then
    find_benchmark_json | xargs -r rm -f
    if ! "${gradle[@]}" :baselineprofile:connectedBenchmarkReleaseAndroidTest > "$work/logs/benchmark-before.log" 2>&1; then
        tail -n 200 "$work/logs/benchmark-before.log"
        exit 1
    fi
    mapfile -t files < <(find_benchmark_json)
    if (( ${#files[@]} == 0 )); then
        echo "No benchmarkData JSON after the before run" >&2
        find baselineprofile/build -name '*.json' -print
        exit 1
    fi
    cp "${files[@]}" "$work/before/"
fi
if ! "${gradle[@]}" :androidApp:generateReleaseBaselineProfile > "$work/logs/generate.log" 2>&1; then
    tail -n 200 "$work/logs/generate.log"
    exit 1
fi
cp androidApp/src/release/generated/baselineProfiles/baseline-prof.txt "$work/profile/"
cp androidApp/src/release/generated/baselineProfiles/startup-prof.txt "$work/profile/"
python3 tools/check_baseline_profile.py --coverage-only "$work/profile/baseline-prof.txt"
curl -fsS "http://127.0.0.1:$port/qa/status" > "$work/logs/media-status.json"
python3 - "$work/logs/media-status.json" <<'PY'
import json, sys
counts = json.load(open(sys.argv[1]))["counts"]
segments = sum(value for key, value in counts.items() if key.startswith("GET /media/segment-"))
if not segments:
    raise SystemExit("the player journey fetched no media segments")
print(f"player journeys fetched {segments} media segments")
PY
if [[ "$mode" == "tv" ]]; then
    find_benchmark_json | xargs -r rm -f
    if ! "${gradle[@]}" :baselineprofile:connectedBenchmarkReleaseAndroidTest > "$work/logs/benchmark-after.log" 2>&1; then
        tail -n 200 "$work/logs/benchmark-after.log"
        exit 1
    fi
    mapfile -t files < <(find_benchmark_json)
    if (( ${#files[@]} == 0 )); then
        echo "No benchmarkData JSON after the after run" >&2
        find baselineprofile/build -name '*.json' -print
        exit 1
    fi
    cp "${files[@]}" "$work/after/"
    apk=$(find androidApp/build/outputs/apk/benchmarkRelease -name '*.apk' | head -n 1)
    adb install -r "$apk" > "$work/logs/install.log" 2>&1
    adb shell am broadcast --include-stopped-packages -a androidx.profileinstaller.action.INSTALL_PROFILE \
        org.viptv.experiment/androidx.profileinstaller.ProfileInstallReceiver > "$work/logs/profile-install.log" 2>&1
    adb shell cmd package compile -f -m speed-profile org.viptv.experiment > "$work/logs/compile.log" 2>&1
    adb shell dumpsys package dexopt > "$work/logs/dexopt.txt" 2>&1
    if ! grep -A3 -F "[org.viptv.experiment]" "$work/logs/dexopt.txt" | grep -F "status=speed-profile"; then
        cat "$work/logs/profile-install.log" "$work/logs/compile.log"
        echo "ART did not compile the APK with its baseline profile" >&2
        exit 1
    fi
    adb shell dumpsys package org.viptv.experiment > "$work/logs/package.txt" 2>&1 || true
fi
