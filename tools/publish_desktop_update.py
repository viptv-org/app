#!/usr/bin/env python3
"""Publish a desktop build as the app's update feed (docs/APP_UPDATES.md).

    python3 tools/publish_desktop_update.py <artifact> <feed-dir> --base-url <origin>/updates/desktop/<slug>
        [--version-code N --version-name NAME] [--notes TEXT] [--min-supported CODE] [--keep N]

<artifact> is one of:
  - the createDistributable app image directory (composeApp/build/compose/binaries/main/app/VIPTV-Experiment),
    packed here as viptv-<code>.tar.gz (kind "archive");
  - a .tar.gz of that directory (kind "archive");
  - a .deb from packageDeb (kind "deb");
  - a .msi or .dmg (kind "msi" / "dmg"), which need --version-code and --version-name.

The version comes from the launcher options the build writes (-Dviptv.version.code / -Dviptv.version.name)
unless given. The artifact is copied first and update.json written last, each through a rename, so the
feed never names a missing file. Older viptv-* artifacts beyond the newest --keep (default 2) are removed.

Serve <feed-dir> at <server origin>/updates/desktop/<slug>/: linux-x64, linux-x64-deb, windows-x64, macos-arm64, ...
"""
import argparse
import glob
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile

PACKAGE_DIR = "VIPTV-Experiment"
CODE = re.compile(r"-Dviptv\.version\.code=(\d+)")
NAME = re.compile(r"-Dviptv\.version\.name=(\S+)")
EXTENSIONS = {"archive": ".tar.gz", "deb": ".deb", "msi": ".msi", "dmg": ".dmg"}


def version_from_cfg(text):
    code = CODE.search(text)
    name = NAME.search(text)
    return (int(code.group(1)) if code else None, name.group(1) if name else None)


def version_from_image(image):
    for cfg in glob.glob(os.path.join(image, "lib", "app", "*.cfg")):
        with open(cfg, encoding="utf-8") as source:
            found = version_from_cfg(source.read())
        if found[0]:
            return found
    return None, None


def version_from_tar(fileobj, mode):
    with tarfile.open(fileobj=fileobj, mode=mode) as archive:
        for member in archive.getmembers():
            if member.isfile() and re.search(r"lib/app/[^/]+\.cfg$", member.name):
                found = version_from_cfg(archive.extractfile(member).read().decode("utf-8"))
                if found[0]:
                    return found
    return None, None


def version_from_deb(path):
    tar = subprocess.run(["dpkg-deb", "--fsys-tarfile", path], check=True, capture_output=True).stdout
    return version_from_tar(io.BytesIO(tar), "r:")


def pack_image(image, target):
    if not os.access(os.path.join(image, "bin", PACKAGE_DIR), os.X_OK):
        sys.exit(f"{image} is not a {PACKAGE_DIR} app image (no executable bin/{PACKAGE_DIR})")
    with tarfile.open(target, "w:gz") as archive:
        archive.add(image, arcname=PACKAGE_DIR)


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


def kind_of(artifact):
    if os.path.isdir(artifact) or artifact.endswith((".tar.gz", ".tgz")):
        return "archive"
    for kind in ("deb", "msi", "dmg"):
        if artifact.endswith("." + kind):
            return kind
    sys.exit(f"unknown artifact type: {artifact}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("artifact")
    parser.add_argument("feed_dir")
    parser.add_argument("--base-url", required=True,
                        help="absolute URL the feed directory is served at, e.g. https://server.example/updates/desktop/linux-x64")
    parser.add_argument("--version-code", type=int)
    parser.add_argument("--version-name")
    parser.add_argument("--notes")
    parser.add_argument("--min-supported", type=int)
    parser.add_argument("--keep", type=int, default=2, help="artifacts to keep, newest first (default 2)")
    args = parser.parse_args()

    base = args.base_url.lower()
    loopback = re.match(r"http://(127\.0\.0\.1|localhost)(:\d+)?/", base + "/")
    if not (base.startswith("https://") or loopback):
        sys.exit("--base-url must be https (plain http only on 127.0.0.1 or localhost)")

    artifact = args.artifact.rstrip("/")
    kind = kind_of(artifact)
    if os.path.isdir(artifact):
        code, name = version_from_image(artifact)
    elif kind == "archive":
        with open(artifact, "rb") as source:
            code, name = version_from_tar(source, "r:gz")
    elif kind == "deb":
        code, name = version_from_deb(artifact)
    else:
        code, name = None, None
    code = args.version_code or code
    name = args.version_name or name
    if not code or not name:
        sys.exit("no version in the artifact: pass --version-code and --version-name")

    os.makedirs(args.feed_dir, exist_ok=True)
    file_name = f"viptv-{code}{EXTENSIONS[kind]}"
    target = os.path.join(args.feed_dir, file_name)
    if os.path.isdir(artifact):
        pack_image(artifact, target + ".tmp")
    else:
        shutil.copyfile(artifact, target + ".tmp")
    os.replace(target + ".tmp", target)
    feed = {
        "version_code": code,
        "version_name": name,
        "url": args.base_url.rstrip("/") + "/" + file_name,
        "sha256": sha256(target),
        "size": os.path.getsize(target),
        "kind": kind,
    }
    if args.notes:
        feed["notes"] = args.notes
    if args.min_supported:
        feed["min_supported_version_code"] = args.min_supported
    write_atomically(os.path.join(args.feed_dir, "update.json"), (json.dumps(feed, indent=2) + "\n").encode())

    pattern = re.compile(r"viptv-(\d+)\.")
    published = sorted((path for path in glob.glob(os.path.join(args.feed_dir, "viptv-*")) if pattern.search(os.path.basename(path))),
                       key=lambda path: int(pattern.search(os.path.basename(path)).group(1)), reverse=True)
    for stale in published[max(args.keep, 1):]:
        if os.path.basename(stale) != file_name:
            os.remove(stale)
    print(json.dumps(feed, indent=2))


if __name__ == "__main__":
    main()
