#!/usr/bin/env bash
# Install the Linux desktop app for the current user (docs/APP_UPDATES.md):
#
#   tools/install_desktop_linux.sh <viptv-N.tar.gz | https://server/updates/desktop/linux-x64/update.json>
#
# Unpacks the build into $VIPTV_INSTALL_ROOT (default $XDG_DATA_HOME/viptv-experiment/app) as
# versions/<versionCode>, points the `current` link at it and adds a launcher to the desktop menu.
# The app updates itself in that layout from then on.
set -euo pipefail

die() { printf 'error: %s\n' "$*" >&2; exit 1; }
[ $# -eq 1 ] || die "usage: $0 <archive.tar.gz | update.json URL>"
data=${XDG_DATA_HOME:-$HOME/.local/share}
root=${VIPTV_INSTALL_ROOT:-$data/viptv-experiment/app}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

source=$1
case $source in
    http://*|https://*)
        curl -fsSL "$source" -o "$work/update.json"
        read -r url sha < <(python3 -c 'import json,sys; f=json.load(open(sys.argv[1])); print(f["url"], f["sha256"])' "$work/update.json")
        curl -fSL "$url" -o "$work/app.tar.gz"
        echo "$sha  $work/app.tar.gz" | sha256sum -c --quiet - || die "the download does not match the feed's sha256"
        source=$work/app.tar.gz ;;
esac
[ -f "$source" ] || die "no archive at $source"

mkdir -p "$work/image"
tar -xzf "$source" -C "$work/image" --strip-components=1 --no-same-owner
[ -x "$work/image/bin/VIPTV-Experiment" ] || die "$source is not a VIPTV desktop archive"
code=$(grep -ho -- '-Dviptv\.version\.code=[0-9]*' "$work"/image/lib/app/*.cfg | head -n1 | cut -d= -f2)
[ -n "$code" ] || die "$source has no version"

mkdir -p "$root/versions"
rm -rf "$root/versions/$code"
mv "$work/image" "$root/versions/$code"
ln -sfn "versions/$code" "$root/current.next"
mv -T "$root/current.next" "$root/current"

mkdir -p "$data/applications"
cat > "$data/applications/viptv-experiment.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=VIPTV
Exec="$root/current/bin/VIPTV-Experiment"
Icon=$root/current/lib/VIPTV-Experiment.png
Categories=AudioVideo;Video;Player;
Terminal=false
EOF
echo "VIPTV $code installed in $root"
