#!/usr/bin/env bash
# Runs every test class that reads the repository's sources, plus scripts/ci/tests.
set -uo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

list_rule_tests() {
  local dir file package
  for dir in "$root/composeApp/src/desktopTest/kotlin" "$root/composeApp/src/commonTest/kotlin"; do
    [[ -d $dir ]] || continue
    while IFS= read -r file; do
      grep -oE '"(src(/[^"]*)?|\.\./[^"]*)"' "$file" \
        | sed 's/^"//; s/"$//' \
        | grep -vE 'composeResources|/resources/' \
        | grep -q . || continue
      package=$(sed -n 's/^package[[:space:]]\{1,\}\([A-Za-z0-9_.]*\).*/\1/p' "$file" | head -n 1)
      [[ -n $package ]] || continue
      printf '%s.%s\n' "$package" "$(basename "$file" .kt)"
    done < <(find "$dir" -name '*Test.kt' -type f -print | LC_ALL=C sort)
  done
}

if [[ ${1:-} == --list ]]; then
  list_rule_tests
  exit 0
fi

started=$SECONDS
export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}
filters=()
while IFS= read -r filter; do
  [[ -n $filter ]] && filters+=(--tests "$filter")
done < <(list_rule_tests)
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
printf 'rule-tests: %d classes in %ds\n' "$(( ${#filters[@]} / 2 ))" "$(( SECONDS - started ))"
exit "$status"
