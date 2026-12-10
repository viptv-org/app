#!/usr/bin/env bash
# Longest-processing-time split over the checked-in durations so a new class lands in the least-loaded shard.
# @RealPlayerTest classes start libmpv and run in their own job (real-player mode), never in a shard.
set -euo pipefail

shards=${SHARDS:-4}
shard=${SHARD:-0}
mode=${1:-list}
root=$(cd "$(dirname "$0")/.." && pwd)
test_dirs=("$root/composeApp/src/desktopTest/kotlin" "$root/composeApp/src/commonTest/kotlin")
durations_file="$root/tools/desktop-test-durations.txt"

if [[ ! "$shards" =~ ^[1-9][0-9]*$ || ! "$shard" =~ ^[0-9]+$ ]] || (( shard >= shards )); then
  echo "SHARDS must be positive and SHARD must be in [0, SHARDS)." >&2
  exit 2
fi

test_classes() {
  local select=$1 dir
  for dir in "${test_dirs[@]}"; do
    find "$dir" -name '*Test.kt' -print0 \
      | xargs -0 -r grep "$select" -x -E '@RealPlayerTest[[:space:]]*' \
      | sed "s#^$dir/##"
  done | sed 's#/#.#g; s#\.kt$##' | LC_ALL=C sort -u
}

mapfile -t classes < <(test_classes -L)
mapfile -t real_player_classes < <(test_classes -l)

assignment() {
  printf '%s\n' "${classes[@]}" | awk -v shards="$shards" -v durations="$durations_file" '
    function minidx(loads,    i, m, mi) {
      m = loads[0]; mi = 0
      for (i = 1; i < shards; i++) {
        if (loads[i] < m) { m = loads[i]; mi = i }
      }
      return mi
    }
    BEGIN {
      while ((getline < durations) > 0) dur[$2] = $1
      close(durations)
    }
    {
      cls[++n] = $0
      eff[n] = (dur[$0] != "" ? dur[$0] : 5)
    }
    END {
      for (i = 1; i <= n; i++) order[i] = i
      for (i = 2; i <= n; i++) {
        k = order[i]; d = eff[k]; c = cls[k]; j = i - 1
        while (j >= 1 && (eff[order[j]] < d || (eff[order[j]] == d && cls[order[j]] > c))) {
          order[j + 1] = order[j]; j--
        }
        order[j + 1] = k
      }
      for (i = 0; i < shards; i++) loads[i] = 0
      for (i = 1; i <= n; i++) {
        k = order[i]
        m = minidx(loads)
        print m, cls[k]
        loads[m] += eff[k]
      }
    }
  '
}

case "$mode" in
  list)
    assignment | awk -v shard="$shard" '$1 == shard { print $2 }'
    ;;
  count)
    printf '%s\n' "${#classes[@]}"
    ;;
  real-player)
    printf '%s\n' "${real_player_classes[@]}"
    ;;
  check)
    assignment | awk -v shards="$shards" -v total="${#classes[@]}" '
      { n[$1]++; seen[$2]++ }
      END {
        assigned = 0
        for (i = 0; i < shards; i++) {
          assigned += n[i]
          if (!n[i]) bad = 1
        }
        if (assigned != total || total == 0) bad = 1
        for (c in seen) if (seen[c] != 1) {
          printf "class assigned %d times: %s\n", seen[c], c
          bad = 1
        }
        printf "%d test classes across %d shards, no class skipped or double-run\n", total, shards
        exit (bad ? 1 : 0)
      }'
    ;;
  *)
    printf 'usage: %s [list|count|check|real-player]\n' "$0" >&2
    exit 2
    ;;
esac