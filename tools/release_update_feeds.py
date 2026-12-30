#!/usr/bin/env python3
"""Write the update feeds for a GitHub release (docs/APP_UPDATES.md).

    python3 tools/release_update_feeds.py <assets-dir> <out-dir> --base-url <release download address> --commit <tag>
        [--current <dir with the published feeds>]

Writes update-android.json and update-<slug>.json for the installers in <assets-dir>. Every url is the
asset's own address under --base-url. Everything is checked before the first feed is written: an APK
needs the pinned release key and the version of --commit, an installer the version of --commit. A feed
in --current with a higher version code is kept, so publishing an older release changes nothing.
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path
from urllib.parse import quote

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_signing import verify_apk
from check_apk_abis import SHIPPED_ABIS, packaged_abis, verify
from check_packaged_version import NATIVE_INSTALLERS, ROOT, commit, native_installer_name
from publish_android_update import sha256, write_atomically
from publish_desktop_update import version_from_deb, version_from_tar


def entry(asset, base_url):
    return {"url": f"{base_url}/{quote(asset.name, safe='')}", "sha256": sha256(asset), "size": asset.stat().st_size}


def android_feed(apks, version, base_url, ref):
    universal, splits = None, {}
    for apk in apks:
        verify_apk(apk, ref)
        _, abis = packaged_abis(apk)
        verify(apk, abis)
        if abis == sorted(SHIPPED_ABIS):
            if universal:
                raise ValueError(f"Two universal APKs: {universal.name} and {apk.name}")
            universal = apk
        elif len(abis) == 1 and abis[0] in SHIPPED_ABIS:
            if abis[0] in splits:
                raise ValueError(f"Two APKs for {abis[0]}: {splits[abis[0]].name} and {apk.name}")
            splits[abis[0]] = apk
        else:
            raise ValueError(f"{apk.name} packages ABIs {abis or 'none'}")
    if not universal:
        raise ValueError("The release has single-ABI APKs but no universal one")
    feed = {**version, **entry(universal, base_url)}
    if splits:
        feed["apks"] = {abi: entry(splits[abi], base_url) for abi in SHIPPED_ABIS if abi in splits}
    return feed


def desktop_feeds(installers, version, base_url):
    feeds = {}
    for installer in installers:
        if not installer.name.startswith("viptv-desktop-native-") or installer.name.endswith(".sha256"):
            continue
        found = next(((slug, kind) for kind, (platform, slug, suffix) in NATIVE_INSTALLERS.items()
                      if installer.name.startswith(f'viptv-desktop-native-{platform}-') and installer.name.endswith(suffix)), None)
        if not found:
            raise ValueError(f"{installer.name} doesn't name its system or native installer kind")
        slug, kind = found
        if slug in feeds:
            raise ValueError(f"Two installers for {slug}")
        if installer.name != native_installer_name(kind, version["version_name"]):
            raise ValueError(f"{installer.name} doesn't carry the release's version {version['version_name']}")
        if kind in ("deb", "archive"):
            if kind == "deb":
                packaged = version_from_deb(str(installer))
            else:
                with installer.open("rb") as archive:
                    packaged = version_from_tar(archive, "r:gz")
            if None in packaged:
                raise ValueError(f"{installer.name} carries no version, so it can't be in an update feed")
            if packaged != (version["version_code"], version["version_name"]):
                raise ValueError(f"{installer.name} is version {packaged}, not {version['version_name']}")
        feeds[slug] = {**version, **entry(installer, base_url), "kind": kind}
    return feeds


def newer(published, feed):
    return published.is_file() and json.loads(published.read_text())["version_code"] > feed["version_code"]


def write_feeds(assets, out, base_url, ref, current=None, root=ROOT):
    if not base_url.startswith("https://"):
        raise ValueError("--base-url must be https")
    count, sha = commit(root, ref)
    version = {"version_code": 1000 + count, "version_name": f"0.1.{count}+{sha}"}
    files = sorted(path for path in assets.iterdir() if path.is_file())
    apks = [path for path in files if path.suffix == ".apk"]
    feeds = desktop_feeds(files, version, base_url.rstrip("/"))
    if apks:
        feeds["android"] = android_feed(apks, version, base_url.rstrip("/"), ref)
    out.mkdir(parents=True, exist_ok=True)
    written = []
    for name, feed in sorted(feeds.items()):
        file = f"update-{name}.json"
        if current and newer(current / file, feed):
            print(f"{file} keeps a newer version than {version['version_name']}")
            continue
        write_atomically(str(out / file), (json.dumps(feed, indent=2) + "\n").encode())
        written.append(file)
        print(f"{file}: {version['version_name']}")
    if not feeds:
        print("The release has no Android or desktop build")
    return written


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("assets", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--current", type=Path)
    args = parser.parse_args()
    try:
        write_feeds(args.assets, args.out, args.base_url, args.commit, args.current)
    except subprocess.CalledProcessError as error:
        sys.exit(f"{error.cmd[0]} failed: {error.stderr or error.returncode}")
    except ValueError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
