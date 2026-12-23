#!/usr/bin/env python3
"""Publish Android APKs as the app's update feed (docs/APP_UPDATES.md).

    python3 tools/publish_android_update.py <universal-apk> <feed-dir> --base-url <origin>/updates/android \
        [--split <split-apk> ...] [--notes TEXT] [--min-supported CODE] [--keep N]

Reads the APKs' package, versionCode and versionName with `aapt2 dump badging`
and their ABIs from the APK zip. The first APK is the universal build (every
shipped ABI): it is copied to <feed-dir>/viptv-<versionCode>.apk and named by
the feed's top-level url, sha256 and size, so clients that ignore the ABI map
keep updating from it. Each split APK is a single-ABI build of the same commit,
given as --split or in the VIPTV_ANDROID_SPLIT_APKS environment variable
(os.pathsep-separated); it is copied to <feed-dir>/viptv-<versionCode>-<abi>.apk
and listed under "apks" keyed by ABI.

Every file is copied through a temporary file and a rename and update.json is
written last, so a client never sees a feed that points at a missing or
half-written APK. Files of older versions are removed after the feed is written,
keeping the newest --keep version codes (default 2) with all their files.

Serve <feed-dir> at <server origin>/updates/android/.
"""
import argparse
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from check_apk_abis import SHIPPED_ABIS, packaged_abis, verify

PACKAGE = "org.viptv.experiment"
SPLIT_APKS_ENV = "VIPTV_ANDROID_SPLIT_APKS"

def find_aapt2():
    found = shutil.which("aapt2")
    if found:
        return found
    for sdk in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
                os.path.expanduser("~/.local/android-sdk"), os.path.expanduser("~/Android/Sdk")):
        if not sdk:
            continue
        candidates = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2")))
        if candidates:
            return candidates[-1]
    sys.exit("aapt2 not found: set ANDROID_HOME or put aapt2 on PATH")

def badging(apk):
    out = subprocess.run([find_aapt2(), "dump", "badging", apk], check=True, capture_output=True, text=True).stdout
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out, re.M)
    if not match:
        sys.exit("could not read the package line from aapt2 dump badging")
    return match.group(1), int(match.group(2)), match.group(3)

def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as source:
        for block in iter(lambda: source.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()

def write_atomically(path, data):
    temporary = path + ".tmp"
    with open(temporary, "wb") as target:
        target.write(data)
        target.flush()
        os.fsync(target.fileno())
    os.replace(temporary, path)

def copy_atomically(source, target):
    temporary = target + ".tmp"
    shutil.copyfile(source, temporary)
    os.replace(temporary, target)

def split_apk_paths(arguments):
    extra = [path for path in os.environ.get(SPLIT_APKS_ENV, "").split(os.pathsep) if path]
    return list(arguments) + extra

def validate_universal(apk):
    try:
        verify(apk, SHIPPED_ABIS)
    except ValueError as error:
        sys.exit(f"{apk} is not a universal build: {error}")

def validate_split(apk, package, version_code, version_name):
    try:
        split_package, split_code, split_name = badging(apk)
        _, packaged = packaged_abis(apk)
    except Exception as error:
        sys.exit(f"cannot read {apk}: {error}")
    if split_package != package:
        sys.exit(f"{apk} is {split_package}, not {package}")
    if (split_code, split_name) != (version_code, version_name):
        sys.exit(f"{apk} is version {split_code} ({split_name}), not {version_code} ({version_name})")
    if len(packaged) != 1 or packaged[0] not in SHIPPED_ABIS:
        sys.exit(f"{apk} packages ABIs {packaged or 'none'}, not one shipped ABI")
    abi = packaged[0]
    try:
        verify(apk, [abi])
    except ValueError as error:
        sys.exit(f"{apk} is not a valid {abi} split: {error}")
    return abi

def prune(feed_dir, keep, current_names):
    kept = max(keep, 1)
    versions = {}
    for path in glob.glob(os.path.join(feed_dir, "viptv-*.apk")):
        match = re.fullmatch(r"viptv-(\d+)(?:-[A-Za-z0-9_-]+)?\.apk", os.path.basename(path))
        if not match:
            continue
        versions.setdefault(int(match.group(1)), []).append(path)
    keep_codes = set(sorted(versions, reverse=True)[:kept])
    for code, paths in versions.items():
        if code in keep_codes:
            continue
        for path in paths:
            if os.path.basename(path) not in current_names:
                os.remove(path)

def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("apk", help="the universal APK, packaging every shipped ABI")
    parser.add_argument("feed_dir")
    parser.add_argument("--split", action="append", default=[], metavar="APK",
                        help="a single-ABI split APK of the same build (repeatable)")
    parser.add_argument("--notes")
    parser.add_argument("--min-supported", type=int)
    parser.add_argument("--base-url", required=True,
                        help="absolute URL the feed directory is served at, e.g. https://server.example/updates/android")
    parser.add_argument("--keep", type=int, default=2, help="version codes to keep, newest first (default 2)")
    parser.add_argument("--package", default=PACKAGE)
    args = parser.parse_args()

    base = args.base_url.lower()
    loopback = re.match(r"http://(127\.0\.0\.1|localhost)(:\d+)?/", base + "/")
    if not (base.startswith("https://") or loopback):
        sys.exit("--base-url must be https (plain http only on 127.0.0.1 or localhost)")
    package, version_code, version_name = badging(args.apk)
    if package != args.package:
        sys.exit(f"{args.apk} is {package}, not {args.package}")
    validate_universal(args.apk)
    splits = {}
    for split in split_apk_paths(args.split):
        abi = validate_split(split, package, version_code, version_name)
        if abi in splits:
            sys.exit(f"two split APKs for {abi}: {splits[abi]} and {split}")
        splits[abi] = split
    os.makedirs(args.feed_dir, exist_ok=True)
    base_url = args.base_url.rstrip("/")
    name = f"viptv-{version_code}.apk"
    target = os.path.join(args.feed_dir, name)
    copy_atomically(args.apk, target)
    feed = {
        "version_code": version_code,
        "version_name": version_name,
        "url": base_url + "/" + name,
        "sha256": sha256(target),
        "size": os.path.getsize(target),
    }
    published = [name]
    if splits:
        feed["apks"] = {}
        for abi in SHIPPED_ABIS:
            if abi not in splits:
                continue
            split_name = f"viptv-{version_code}-{abi}.apk"
            split_target = os.path.join(args.feed_dir, split_name)
            copy_atomically(splits[abi], split_target)
            published.append(split_name)
            feed["apks"][abi] = {
                "url": base_url + "/" + split_name,
                "sha256": sha256(split_target),
                "size": os.path.getsize(split_target),
            }
    if args.notes:
        feed["notes"] = args.notes
    if args.min_supported:
        feed["min_supported_version_code"] = args.min_supported
    write_atomically(os.path.join(args.feed_dir, "update.json"), (json.dumps(feed, indent=2) + "\n").encode())
    prune(args.feed_dir, args.keep, set(published))
    print(json.dumps(feed, indent=2))

if __name__ == "__main__":
    main()
