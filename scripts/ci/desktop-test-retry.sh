#!/usr/bin/env bash
# Runs desktopTest over the classes in $1, then reruns its failed tests once; a test that passes on the rerun is recorded as a flake.
set -uo pipefail

filters=$1
shift
options=("$@")
results=composeApp/build/test-results/desktopTest
reports=composeApp/build/reports/test-guardrails
first=$(mktemp -d)
max_retried=25

prebuilt=()
[[ ${DESKTOP_TEST_PREBUILT:-} == 1 ]] && prebuilt=(
    -x compileKotlinDesktop -x compileTestKotlinDesktop \
    -x compileDesktopMainJava -x compileDesktopTestJava \
    -x desktopJar -x desktopProcessResources -x desktopTestProcessResources \
    -x desktopMainClasses -x desktopTestClasses \
    -x assembleDesktopMainResources -x assembleDesktopTestResources \
    -x buildDesktopMpv -x buildDesktopEngine -x buildDesktopTorrent \
    -x checkDesktopMainComposeLibrariesCompatibility \
    -x checkDesktopTestComposeLibrariesCompatibility \
    -x kmpPartiallyResolvedDependenciesChecker
)

run() { "$(dirname "$0")/gradle-retry.sh" ./gradlew "${options[@]}" :composeApp:desktopTest "${prebuilt[@]}" "$@"; }

args=()
while IFS= read -r test; do [[ -n $test ]] && args+=(--tests "$test"); done < "$filters"
run "${args[@]}" && exit 0
status=$?

mapfile -t retry < <(python3 scripts/ci/desktop-flakes.py failed --results "$results")
if (( ${#retry[@]} == 0 || ${#retry[@]} > max_retried )); then
  echo "Not retrying: ${#retry[@]} failed tests (retry covers 1 to $max_retried failed tests)." >&2
  exit "$status"
fi
if [[ -n $(find "$reports" -path '*/leaks/*' -o -path '*/crashes/*' -o -name '*.halt.txt' 2>/dev/null) ]]; then
  echo "Not retrying: a test leaked controller coroutines, threw an uncaught exception or halted after a timeout." >&2
  exit "$status"
fi

cp -r "$results/." "$first/results"
[[ -d $reports ]] && cp -r "$reports" "$first/reports"
printf 'Retrying %d failed tests once:\n' "${#retry[@]}"
printf '  %s\n' "${retry[@]}"
args=()
for test in "${retry[@]}"; do args+=(--tests "$test"); done
run "${args[@]}"
rerun=$?

merged=$(mktemp -d)
python3 scripts/ci/desktop-flakes.py merge --first "$first/results" --results "$results" --output "$merged"
rm -rf "$results" && mkdir -p "$results" && cp -r "$merged/." "$results/"
if [[ -d $first/reports ]]; then mkdir -p "$reports" && cp -rn "$first/reports/." "$reports/"; fi
exit "$rerun"
