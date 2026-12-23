#!/usr/bin/env bash
# Runs every test that reads the repository's sources, plus scripts/ci/tests.
set -uo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

if [[ ${1:-} == --list ]]; then
  exec python3 "$root/tools/rule-tests.py" --list
fi

started=$SECONDS
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}
filters=()
while IFS= read -r filter; do
  [[ -n $filter ]] && filters+=(--tests "$filter")
done < <(python3 "$root/tools/rule-tests.py" --list)
if [[ ${#filters[@]} -eq 0 ]]; then
  echo "rule-tests: no source-reading tests found" >&2
  exit 1
fi
status=0
common=$(git -C "$root" rev-parse --path-format=absolute --git-common-dir)
heavy=$(dirname "$(dirname "$common")")/scripts/agents/heavy.sh
if [[ -x $heavy ]]; then
  "$heavy" bash tools/dev-build.sh test --max-workers=1 -Dorg.gradle.daemon.idletimeout=900000 "${filters[@]}" --rerun || status=$?
else
  bash tools/dev-build.sh test --max-workers=1 -Dorg.gradle.daemon.idletimeout=900000 "${filters[@]}" --rerun || status=$?
fi
python3 -m unittest discover -s scripts/ci/tests || status=1
printf 'rule-tests: %d filters in %ds\n' "$(( ${#filters[@]} / 2 ))" "$(( SECONDS - started ))"
exit "$status"
