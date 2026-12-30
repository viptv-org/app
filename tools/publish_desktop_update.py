#!/usr/bin/env python3
"""Publish a desktop build as the app's update feed (docs/APP_UPDATES.md).

    python3 tools/publish_desktop_update.py <artifact> <feed-dir> --base-url <origin>/updates/desktop/<slug>
        [--version-code N --version-name NAME] [--notes TEXT] [--min-supported CODE] [--keep N]

Pass a native Linux app directory, its .tar.gz archive or .deb, or a native Windows MSI
with --version-code and --version-name. The feed keeps the two newest builds by default.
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
import tarfile
import tempfile

PACKAGE_DIR = "VIPTV"
CODE = re.compile(r"-Dviptv\.version\.code=(\d+)")
NAME = re.compile(r"-Dviptv\.version\.name=(\S+)")
EXTENSIONS = {"archive": ".tar.gz", "deb": ".deb", "msi": ".msi"}


def version_from_cfg(text):
    code = CODE.search(text)
    name = NAME.search(text)
    return (int(code.group(1)) if code else None, name.group(1) if name else None)


def version_from_image(image):
    if os.path.exists(os.path.join(image, "lib", "runtime")):
        return None, None
    for cfg in glob.glob(os.path.join(image, "lib", "app", "*.cfg")):
        with open(cfg, encoding="utf-8") as source:
            found = version_from_cfg(source.read())
        if found[0]:
            return found
    return None, None


def version_from_tar(fileobj, mode):
    with tarfile.open(fileobj=fileobj, mode=mode) as archive:
        members = archive.getmembers()
        if any(re.search(r"(?:^|/)lib/runtime(?:/|$)", member.name) for member in members):
            return None, None
        for member in members:
            if member.isfile() and re.search(r"lib/app/[^/]+\.cfg$", member.name):
                found = version_from_cfg(archive.extractfile(member).read().decode("utf-8"))
                if found[0]:
                    return found
    return None, None


def version_from_deb(path):
    with tempfile.TemporaryFile() as tar:
        subprocess.run(["dpkg-deb", "--fsys-tarfile", path], check=True, stdout=tar)
        tar.seek(0)
        return version_from_tar(tar, "r:")


def pack_image(image, target):
    if not os.access(os.path.join(image, "bin", PACKAGE_DIR), os.X_OK):
        sys.exit(f"{image} is not a {PACKAGE_DIR} app image (no executable bin/{PACKAGE_DIR})")
    with tarfile.open(target, "w:gz", compresslevel=9) as archive:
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
    for kind in ("deb", "msi"):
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
        code, name = args.version_code, args.version_name
        if not code or not name or os.path.basename(artifact) != f"viptv-desktop-native-windows-x64-{name}.msi":
            sys.exit("pass the verified native MSI and its --version-code and --version-name")
        if not re.fullmatch(rf"0\.1\.{code - 1000}\+[0-9a-f]{{7,40}}", name):
            sys.exit("the MSI version code and name do not match")
    if not code or not name:
        sys.exit("no native desktop version in the artifact")
    if (args.version_code is not None and args.version_code != code) or (args.version_name and args.version_name != name):
        sys.exit("the requested version does not match the native build")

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
