#!/usr/bin/env bash
# Point the app's built-in update address at a published release (docs/APP_UPDATES.md).
# Usage: GH_REPO=<owner/repo> scripts/ci/publish-release-feeds.sh <release tag> <work dir>
# The feeds are assets of the release tagged VIPTV_FEED_TAG, so their address never changes.
set -euo pipefail
tag=$1 work=$2
feed_tag=${VIPTV_FEED_TAG:-update-feed}
downloads=${GITHUB_SERVER_URL:-https://github.com}/$GH_REPO/releases/download
root=$(CDPATH='' cd -- "$(dirname -- "$0")/../.." && pwd)
[ "$tag" != "$feed_tag" ] || { echo "$feed_tag holds the feeds; name an app release"; exit 2; }
mkdir -p "$work/assets" "$work/current" "$work/out"
gh release download "$tag" --dir "$work/assets"
published=
if names=$(gh release view "$feed_tag" --json assets --jq '.assets[].name'); then
    published=yes
    for name in $names; do gh release download "$feed_tag" --dir "$work/current" --pattern "$name"; done
fi
python3 "$root/tools/release_update_feeds.py" "$work/assets" "$work/out" --base-url "$downloads/$tag" --commit "$tag" --current "$work/current"
shopt -s nullglob
feeds=("$work"/out/update-*.json)
[ ${#feeds[@]} -gt 0 ] || { echo "No feed changed"; exit 0; }
if [ -n "$published" ]; then
    gh release upload "$feed_tag" "${feeds[@]}" --clobber
else
    gh release create "$feed_tag" "${feeds[@]}" --prerelease --title "Update feed" \
        --notes "The installed apps read their updates from these files. Nothing to install here: the builds are in the other releases."
fi
for feed in "${feeds[@]}"; do
    curl -fsSL --retry 5 --retry-all-errors "$downloads/$feed_tag/$(basename "$feed")" | cmp - "$feed"
    for url in $(python3 -c 'import json, sys; feed = json.load(open(sys.argv[1])); print(feed["url"], *(apk["url"] for apk in feed.get("apks", {}).values()))' "$feed"); do
        curl -fsSIL --retry 5 --retry-all-errors -o /dev/null "$url"
    done
done
echo "Published: $(printf '%s ' "${feeds[@]##*/}")"
