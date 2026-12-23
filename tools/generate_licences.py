#!/usr/bin/env python3
"""Generate each platform's open-source licence rows and packaged texts from resolved dependencies."""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import platform as host_platform
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / "native/core"
EXTRA_INDEX = ROOT / "licenses/extra/index.json"
GENERATED_DIR = ROOT / "composeApp/build/generated/licences"

LICENCE_NAMES = {
    "Apache-2.0": "Apache License 2.0",
    "Apache-2.0-only": "Apache License 2.0",
    "Apache-2.0-or-later": "Apache License 2.0",
    "MIT": "MIT License",
    "MIT-0": "MIT No Attribution License",
    "BSD-2-Clause": "BSD 2-Clause License",
    "BSD-3-Clause": "BSD 3-Clause License",
    "BSD-4-Clause": "BSD 4-Clause License",
    "0BSD": "BSD Zero Clause License",
    "ISC": "ISC License",
    "MPL-1.1": "Mozilla Public License 1.1",
    "MPL-2.0": "Mozilla Public License 2.0",
    "LGPL-2.0-only": "GNU Lesser General Public License v2",
    "LGPL-2.1-only": "GNU Library General Public License v2.1",
    "LGPL-2.1-or-later": "GNU Lesser General Public License v2.1 or later",
    "LGPL-3.0-only": "GNU Lesser General Public License v3",
    "LGPL-3.0-or-later": "GNU Lesser General Public License v3 or later",
    "GPL-2.0-only": "GNU General Public License v2",
    "GPL-2.0-or-later": "GNU General Public License v2 or later",
    "GPL-3.0-only": "GNU General Public License v3",
    "GPL-3.0-or-later": "GNU General Public License v3 or later",
    "AGPL-3.0-only": "GNU Affero General Public License v3",
    "Unlicense": "The Unlicense",
    "Zlib": "zlib License",
    "CC0-1.0": "CC0",
    "BSL-1.0": "Boost Software License 1.0",
    "Unicode-3.0": "Unicode License 3.0",
    "Unicode-DFS-2016": "Unicode License Agreement - Data Files and Software (2016)",
    "NCSA": "University of Illinois/NCSA Open Source License",
    "EPL-1.0": "Eclipse Public License 1.0",
    "EPL-2.0": "Eclipse Public License 2.0",
    "CDDL-1.0": "Common Development and Distribution License 1.0",
    "OFL-1.1": "SIL Open Font License 1.1",
    "WTFPL": "WTFPL",
    "BlueOak-1.0.0": "Blue Oak Model License 1.0.0",
    "CC-BY-4.0": "Creative Commons Attribution 4.0",
    "CDLA-Permissive-2.0": "Community Data License Agreement – Permissive 2.0",
    "GPL": "GNU General Public License v2 or later",
    "LGPL": "GNU Lesser General Public License v2.1 or later",
    "Apache": "Apache License 2.0",
}


def display_licence(raw: str | None) -> str:
    if not raw:
        return ""
    value = " ".join(raw.replace("spdx:", "").split()).strip().strip("()")
    if not value:
        return ""
    folded = value.lower()
    if " " in value and not re.search(r"\s+(OR|AND|WITH)\s+", value) and "/" not in value:
        tokens = value.split()
        if len(tokens) > 1 and all(token in LICENCE_NAMES for token in tokens):
            mapped = list(dict.fromkeys(LICENCE_NAMES[token] for token in tokens))
            return " or ".join(mapped) if len(mapped) > 1 else mapped[0]
    if re.search(r"\s+(OR|AND)\s+", value):
        for split, join in ((r"\s+OR\s+", " or "), (r"\s+AND\s+", " and ")):
            if re.search(split, value):
                parts = re.split(split, value)
                mapped = [display_licence(part) for part in parts]
                unique = list(dict.fromkeys(mapped))
                if all(unique):
                    if len(unique) == 1:
                        return unique[0]
                    return join.join(unique)
    if "/" in value and all(part.strip() in LICENCE_NAMES for part in value.split("/")):
        parts = [display_licence(part) for part in value.split("/")]
        unique = list(dict.fromkeys(parts))
        return " or ".join(unique)
    if "apache" in folded and ("2.0" in folded or "2" == folded.rsplit(" ", 1)[-1]):
        return "Apache License 2.0"
    if folded in ("mit license", "the mit license", "the mit license (mit)", "mit licence"):
        return "MIT License"
    if value in LICENCE_NAMES:
        return LICENCE_NAMES[value]
    if value.startswith("(") and value.endswith(")"):
        return display_licence(value[1:-1])
    if " WITH " in value:
        return value
    if value in LICENCE_NAMES:
        return LICENCE_NAMES[value]
    return value


def classify_licence(text: str) -> str:
    lowered = " ".join(text.lower().split())
    if "apache license" in lowered and "version 2.0" in lowered:
        return "Apache License 2.0"
    if "mozilla public license" in lowered and "version 2.0" in lowered:
        return "Mozilla Public License 2.0"
    if "mozilla public license" in lowered and "version 1.1" in lowered:
        return "Mozilla Public License 1.1"
    if "gnu lesser general public license" in lowered and ("version 2.1" in lowered or "v2.1" in lowered):
        return "GNU Lesser General Public License v2.1 or later"
    if "gnu lesser general public license" in lowered and ("version 3" in lowered or "v3" in lowered):
        return "GNU Lesser General Public License v3 or later"
    if "gnu general public license" in lowered and ("version 2" in lowered or "v2" in lowered):
        return "GNU General Public License v2 or later"
    if "gnu general public license" in lowered and ("version 3" in lowered or "v3" in lowered):
        return "GNU General Public License v3 or later"
    if "mit license" in lowered or (
        "permission is hereby granted, free of charge" in lowered and 'the software is provided "as is"' in lowered
    ):
        return "MIT License"
    if "redistribution and use in source and binary forms" in lowered:
        if "neither the name" in lowered or "may not be used to endorse or promote" in lowered:
            return "BSD 3-Clause License"
        return "BSD 2-Clause License"
    if ("permission to use, copy, modify, and/or distribute this software for any purpose with or without fee" in lowered
            or ("permission to use, copy, modify, and distribute this software for any purpose with or without fee" in lowered)):
        return "ISC License"
    if "free and unencumbered software released into the public domain" in lowered:
        return "The Unlicense"
    if "creative commons legal code" in lowered and "cc0 1.0" in lowered:
        return "CC0"
    if "boost software license" in lowered:
        return "Boost Software License 1.0"
    if "eclipse public license - v 2.0" in lowered or "eclipse public license version 2.0" in lowered:
        return "Eclipse Public License 2.0"
    if "eclipse public license - v 1.0" in lowered:
        return "Eclipse Public License 1.0"
    if "this software is provided 'as-is'" in lowered and "altered source versions must be plainly marked" in lowered:
        return "zlib License"
    if "unicode license v3" in lowered or "unicode, inc. license v3" in lowered:
        return "Unicode License 3.0"
    if "unlicense" in lowered and "public domain" in lowered:
        return "The Unlicense"
    return ""


def bytes_sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def decode_text(data: bytes) -> str:
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return data.decode("utf-8", "replace")


def looks_like_text(data: bytes) -> bool:
    if not data or b"\x00" in data[:4096]:
        return False
    return True


LICENCE_FILE = re.compile(r"(?i)^(licen[cs]e|copying|unlicense)([._-].*)?$")
NOTICE_FILE = re.compile(r"(?i)^notice([._-].*)?$")


def licence_file_names(directory: Path, recursive: bool = False) -> list[Path]:
    iterator = directory.rglob("*") if recursive else directory.glob("*")
    files = [path for path in iterator if path.is_file() and LICENCE_FILE.match(path.name)]
    if not files:
        files = [path for path in iterator if path.is_file() and NOTICE_FILE.match(path.name)]
    return sorted(files, key=lambda path: (path.name.lower(), str(path)))


def read_path_texts(paths: list[Path]) -> list[bytes]:
    texts = []
    seen = set()
    for path in paths:
        try:
            data = path.read_bytes()
        except OSError:
            continue
        if not looks_like_text(data) or len(data.strip()) < 40:
            continue
        digest = bytes_sha(data)
        if digest not in seen:
            seen.add(digest)
            texts.append(data)
    return texts


def kotlin_string(value: str) -> str:
    out = ['"']
    for char in value:
        code = ord(char)
        if char == "\\":
            out.append("\\\\")
        elif char == '"':
            out.append('\\"')
        elif char == "$":
            out.append("\\$")
        elif char == "\n":
            out.append("\\n")
        elif char == "\r":
            out.append("\\r")
        elif char == "\t":
            out.append("\\t")
        elif code < 0x20:
            out.append(f"\\u{code:04x}")
        else:
            out.append(char)
    out.append('"')
    return "".join(out)


class ExtraStore:
    def __init__(self):
        self.by_name: dict[tuple[str, str], list[dict]] = {}
        self.entries: dict[str, dict] = {}
        if EXTRA_INDEX.is_file():
            payload = json.loads(EXTRA_INDEX.read_text(encoding="utf-8"))
            for entry in payload.get("entries", []):
                entry = dict(entry)
                entry.setdefault("id", f"{entry['ecosystem']}:{entry['name']}")
                self.entries[entry["id"]] = entry
                self.by_name.setdefault((entry["ecosystem"], entry["name"]), []).append(entry)
        self.used: set[str] = set()

    def lookup(self, ecosystem: str, name: str, licence: str | None = None):
        for entry in self.by_name.get((ecosystem, name), []):
            if licence is None or not entry.get("licence") or display_licence(entry["licence"]) == display_licence(licence):
                self.used.add(entry["id"])
                return entry
        if licence:
            for entry in self.by_name.get((ecosystem, name), []):
                if entry.get("licence") and display_licence(entry["licence"]).lower() == display_licence(licence).lower():
                    self.used.add(entry["id"])
                    return entry
        return None

    def lookup_name(self, ecosystem: str, name: str):
        for entry in self.by_name.get((ecosystem, name), []):
            self.used.add(entry["id"])
            return entry
        return None

    def texts(self, entry: dict) -> list[bytes]:
        paths = entry.get("texts") or ([entry["text"]] if entry.get("text") else [])
        result = []
        for relative in paths:
            path = ROOT / relative
            if not path.is_file():
                raise SystemExit(f"Added licence text is missing: {relative} for {entry.get('id')}")
            data = path.read_bytes()
            if not looks_like_text(data) or len(data.strip()) < 40:
                raise SystemExit(f"Added licence text is empty or binary: {relative} for {entry.get('id')}")
            result.append(data)
        if not result:
            raise SystemExit(f"Added licence entry has no text: {entry.get('id')}")
        return result


class TextStore:
    def __init__(self):
        self.texts: dict[str, bytes] = {}

    def add_generated(self, data: bytes) -> str:
        digest = bytes_sha(data)
        self.texts.setdefault(digest, data)
        return f"licenses/generated/{digest}.txt"

    def add_added(self, texts: list[bytes]) -> list[str]:
        return [self.add_generated(data) for data in texts]


def https_url(value: str | None) -> str:
    if not value:
        return ""
    url = value.strip().replace("git+", "")
    if url.startswith("git://"):
        url = "https://" + url[len("git://"):]
    if url.startswith("http://"):
        url = "https://" + url[len("http://"):]
    if not url.startswith("https://"):
        return ""
    return url.split("?", 1)[0].split("#", 1)[0]


def safe_sources(candidates: list[str | None], fallback: str) -> list[str]:
    for candidate in candidates:
        url = https_url(candidate)
        if url:
            return [url]
    return [fallback]


# --- Maven / Gradle ---------------------------------------------------------

def gradle_coordinate(path: Path) -> tuple[str, str, str] | None:
    parts = path.parts
    try:
        index = parts.index("files-2.1")
    except ValueError:
        return None
    rest = parts[index + 1:]
    if len(rest) < 5:
        return None
    group, name, version = rest[0], rest[1], rest[2]
    if not re.search(r"[A-Za-z]", group):
        return None
    return group, name, version


def pom_for(path: Path, group: str, name: str, version: str) -> Path | None:
    try:
        index = path.parts.index("files-2.1")
    except ValueError:
        return None
    version_dir = Path(*path.parts[:index + 4])
    if not version_dir.is_dir():
        return None
    candidates = sorted(version_dir.glob(f"*/*{name}*{version}*.pom"))
    if not candidates:
        candidates = sorted(version_dir.glob("*/*.pom"))
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def cache_root_for(pom: Path) -> Path | None:
    try:
        index = pom.parts.index("files-2.1")
    except ValueError:
        return None
    return Path(*pom.parts[:index + 1])


def parse_pom(pom: Path, seen: set[Path] | None = None) -> tuple[str, str]:
    if seen is None:
        seen = set()
    resolved = pom.resolve()
    if resolved in seen:
        return "", ""
    seen.add(resolved)
    try:
        tree = ET.parse(pom)
    except (ET.ParseError, OSError):
        return "", ""
    root = tree.getroot()

    def local(tag: str) -> str:
        return tag.rsplit("}", 1)[-1]

    names, urls, scm = [], [], ""
    parent_coordinate = None
    for child in root:
        tag = local(child.tag)
        if tag == "parent":
            fields = {local(field.tag): (field.text or "").strip() for field in child}
            if all(fields.get(key) for key in ("groupId", "artifactId", "version")):
                parent_coordinate = (fields["groupId"], fields["artifactId"], fields["version"])
    for element in root.iter():
        tag = local(element.tag)
        if tag == "licenses":
            for license_element in element:
                if local(license_element.tag) != "license":
                    continue
                license_name = ""
                license_url = ""
                for field in license_element:
                    field_tag = local(field.tag)
                    text = (field.text or "").strip()
                    if field_tag == "name" and text and not license_name:
                        license_name = text
                    elif field_tag == "url" and text and not license_url:
                        license_url = text
                if license_name:
                    names.append(license_name)
                if license_url:
                    urls.append(license_url)
        elif tag == "url" and element.text:
            value = element.text.strip()
            if value:
                urls.append(value)
        elif tag == "scm":
            for field in element:
                if local(field.tag) == "url" and field.text:
                    scm = field.text.strip()
    licence = ""
    for candidate in names:
        mapped = display_licence(candidate)
        if mapped:
            licence = mapped
            break
    source = scm
    if not licence and parent_coordinate:
        cache_root = cache_root_for(pom)
        if cache_root:
            parent_dir = cache_root.joinpath(*parent_coordinate)
            for candidate in sorted(parent_dir.glob("*/*.pom")):
                parent_licence, parent_source = parse_pom(candidate, seen)
                if parent_licence:
                    licence = parent_licence
                    break
                if not source and parent_source:
                    source = parent_source
    return licence, source or (urls[0] if urls else "")


def zip_licence_texts(data: bytes, depth: int = 0) -> list[bytes]:
    primary: list[tuple[str, bytes]] = []
    notices: list[tuple[str, bytes]] = []
    nested: list[tuple[str, bytes]] = []
    try:
        archive = zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile:
        return []
    with archive:
        for info in archive.infolist():
            if info.is_dir():
                continue
            name = info.filename
            base = name.rsplit("/", 1)[-1]
            if depth == 0 and base.lower() == "classes.jar":
                if info.file_size < 64 * 1024 * 1024:
                    try:
                        nested.append((name, archive.read(info)))
                    except (RuntimeError, zipfile.BadZipFile):
                        pass
                continue
            if LICENCE_FILE.match(base):
                if 40 <= info.file_size <= 600_000:
                    try:
                        payload = archive.read(info)
                    except (RuntimeError, zipfile.BadZipFile):
                        continue
                    if looks_like_text(payload) and base.lower() != "license.html":
                        primary.append((name, payload))
            elif NOTICE_FILE.match(base):
                if 40 <= info.file_size <= 200_000:
                    try:
                        payload = archive.read(info)
                    except (RuntimeError, zipfile.BadZipFile):
                        continue
                    if looks_like_text(payload):
                        notices.append((name, payload))
    chosen = primary or notices
    texts = []
    seen = set()
    for _, payload in sorted(chosen):
        digest = bytes_sha(payload)
        if digest not in seen:
            seen.add(digest)
            texts.append(payload)
    if not texts:
        for _, payload in nested:
            for text in zip_licence_texts(payload, depth + 1):
                digest = bytes_sha(text)
                if digest not in seen:
                    seen.add(digest)
                    texts.append(text)
    return texts


PLATFORM_SUFFIX = re.compile(
    r"(?i)-(android|jvm|desktop|wasm-js|wasmjs|iosarm64|iossimulatorarm64|iosx64|uikitarm64|uikitsimarm64|"
    r"uikitarm64main|uikitsimarm64main|macosarm64|macosx64|js|wasm|common|metadata)$"
)


def logical_artifact(name: str) -> str:
    base = name
    while True:
        stripped = PLATFORM_SUFFIX.sub("", base)
        if stripped == base or not stripped:
            return base
        base = stripped


def maven_rows(paths: list[str], platform: str, extras: ExtraStore, store: TextStore, missing: list[str], resolved: list[dict]) -> list[dict]:
    grouped: dict[tuple[str, str, str], list[Path]] = {}
    for raw in paths:
        path = Path(raw)
        coordinate = gradle_coordinate(path)
        if coordinate is None:
            continue
        group, name, version = coordinate
        grouped.setdefault((group, logical_artifact(name), version), []).append(path)
    rows = []
    for (group, name, version), files in sorted(grouped.items()):
        coordinate = f"{group}:{name}"
        resolved.append({"ecosystem": "kotlin", "name": coordinate, "version": version})
        licence = ""
        source = ""
        pom = None
        for path in files:
            raw_coordinate = gradle_coordinate(path)
            if raw_coordinate is None:
                continue
            pom = pom_for(path, raw_coordinate[0], raw_coordinate[1], raw_coordinate[2])
            if pom is not None:
                break
        if pom is not None:
            licence, source = parse_pom(pom)
        texts: list[bytes] = []
        seen = set()
        for path in sorted(files, key=str):
            if not path.is_file() or path.suffix.lower() not in (".jar", ".aar", ".klib", ".zip"):
                continue
            if path.suffix.lower() == ".klib":
                continue
            for data in zip_licence_texts(path.read_bytes()):
                digest = bytes_sha(data)
                if digest not in seen:
                    seen.add(digest)
                    texts.append(data)
        if texts and not licence:
            for data in texts:
                mapped = classify_licence(decode_text(data))
                if mapped:
                    licence = mapped
                    break
        if not texts:
            entry = extras.lookup("maven", coordinate, licence or None)
            if entry is not None:
                licence = licence or display_licence(entry.get("licence"))
                texts = extras.texts(entry)
            else:
                missing.append(f"Kotlin/Java {coordinate}:{version}" + (f" ({licence})" if licence else ""))
                continue
        if not licence:
            licence = "See licence text"
        fallback = f"https://central.sonatype.com/artifact/{group}/{name}/{version}"
        rows.append({
            "name": f"{coordinate} {version}",
            "licence": licence,
            "sources": safe_sources([source], fallback),
            "texts": [store.add_generated(data) for data in texts],
        })
    return rows


# --- Rust -------------------------------------------------------------------

def cargo_environment() -> dict:
    env = os.environ.copy()
    if not env.get("RUSTUP_TOOLCHAIN"):
        try:
            pins = json.loads((ROOT / "tools/android-toolchains.json").read_text())
            env["RUSTUP_TOOLCHAIN"] = pins.get("rust", "")
        except (OSError, ValueError):
            pass
    env.setdefault("CARGO_INCREMENTAL", "0")
    return env


def host_triple() -> str:
    machine = host_platform.machine().lower()
    arch = "aarch64" if machine in ("arm64", "aarch64") else "x86_64"
    system = host_platform.system()
    if system == "Linux":
        return f"{arch}-unknown-linux-gnu" if arch == "x86_64" else f"{arch}-unknown-linux-gnu"
    if system == "Darwin":
        return f"{arch}-apple-darwin"
    if system == "Windows":
        return f"{arch}-pc-windows-msvc"
    raise SystemExit(f"Unsupported host platform for Rust resolution: {system}")


def cargo_packages(env: dict, features: str, target: str) -> dict[tuple[str, str], dict]:
    cmd = [os.environ.get("CARGO", "cargo"), "metadata", "--locked", "--format-version", "1",
           "--manifest-path", str(CORE / "Cargo.toml")]
    raw = subprocess.check_output(cmd, cwd=CORE, env=env, text=True, encoding="utf-8", errors="replace")
    data = json.loads(raw)
    result = {}
    for package in data.get("packages", []):
        result[(package["name"], package["version"])] = package
    return result


def cargo_tree_rows(features: str, targets: list[str], env: dict, platform: str, extras: ExtraStore,
                    store: TextStore, missing: list[str], resolved: list[dict]) -> list[dict]:
    cargo = os.environ.get("CARGO", "cargo")
    rows: dict[tuple[str, str, str], dict] = {}
    packages = None
    for target in targets:
        cmd = [cargo, "tree", "--locked", "-p", "viptv-core", "--features", features,
               "-e", "normal,no-proc-macro", "--target", target, "--prefix", "none", "-f", "{p}|{l}"]
        raw = subprocess.check_output(cmd, cwd=CORE, env=env, text=True, encoding="utf-8", errors="replace")
        for line in raw.splitlines():
            line = line.strip().removesuffix(" (*)")
            if not line or "|" not in line:
                continue
            package, expression = line.split("|", 1)
            match = re.match(r"^(\S+) v(\S+)(?: \((.*)\))?$", package)
            if not match:
                continue
            name, version, source = match.group(1), match.group(2), match.group(3) or ""
            if source.startswith("/") or source.startswith("path+"):
                continue
            if source and not source.startswith(("http://", "https://", "git+", "git://")):
                continue
            key = (name, version, source)
            if key in rows:
                continue
            if packages is None:
                packages = cargo_packages(env, features, target)
            metadata = packages.get((name, version), {})
            licence = display_licence(expression) or display_licence(metadata.get("license"))
            dirs = []
            manifest_path = metadata.get("manifest_path")
            if manifest_path:
                dirs.append(Path(manifest_path).parent)
            source_dir = locate_cargo_source(name, version, source, env)
            if source_dir is not None:
                dirs.insert(0, source_dir)
            dirs.append(Path(source_dir) if source_dir else None)
            texts: list[bytes] = []
            for directory in dirs:
                if directory is None or not directory.is_dir():
                    continue
                paths = licence_file_names(directory)
                if not paths and "git" in source:
                    for parent in directory.parents:
                        if parent.name.startswith("checkouts"):
                            break
                        paths = licence_file_names(parent)
                        if paths:
                            break
                if paths:
                    texts = read_path_texts(paths)
                    if texts:
                        break
            if not texts:
                entry = extras.lookup("rust", name, licence or None)
                if entry is not None:
                    licence = licence or display_licence(entry.get("licence"))
                    texts = extras.texts(entry)
                else:
                    missing.append(f"Rust crate {name} {version}" + (f" ({licence})" if licence else ""))
                    continue
            if not licence:
                licence = "See licence text"
            repo = metadata.get("repository") or metadata.get("homepage") or ""
            fallback = "https://crates.io/crates/" + name
            rows[key] = {
                "name": f"{name} {version}",
                "licence": licence,
                "sources": safe_sources([repo], fallback),
                "texts": [store.add_generated(data) for data in texts],
                "_key": (name, version),
            }
    for row in rows.values():
        resolved.append({"ecosystem": "rust", "name": row["_key"][0], "version": row["_key"][1]})
        row.pop("_key", None)
    return list(rows.values())


def locate_cargo_source(name: str, version: str, source: str, env: dict) -> Path | None:
    cargo_home = Path(env.get("CARGO_HOME") or (Path.home() / ".cargo"))
    index_dirs = sorted((cargo_home / "registry/src").glob("*")) if (cargo_home / "registry/src").is_dir() else []
    for index in index_dirs:
        candidate = index / f"{name}-{version}"
        if candidate.is_dir():
            return candidate
    if "git" in source:
        checkouts = cargo_home / "git/checkouts"
        if checkouts.is_dir():
            for repo in sorted(checkouts.iterdir()):
                if not repo.is_dir():
                    continue
                for revision in sorted(repo.iterdir()):
                    if not revision.is_dir():
                        continue
                    for manifest in revision.rglob("Cargo.toml"):
                        try:
                            text = manifest.read_text(encoding="utf-8", errors="replace")
                        except OSError:
                            continue
                        if re.search(rf'(?m)^name\s*=\s*"{re.escape(name)}"', text):
                            return manifest.parent
    return None


# --- npm --------------------------------------------------------------------

def yarn_lock_packages(path: Path) -> list[tuple[str, str]]:
    packages = []
    if not path.is_file():
        return packages
    current = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#") or line.startswith(" "):
            if current:
                match = re.match(r'\s+version "([^"]+)"', line)
                if match:
                    packages.append((current, match.group(1)))
                    current = None
            continue
        if line.startswith('"') or line.startswith("'") or line[0].isalnum() or line[0] in "@":
            spec = line.rstrip(":").strip().strip('"').strip("'")
            name = spec.rsplit("@", 1)[0] if "@" in spec[1:] else spec.split("@", 1)[0]
            if spec.startswith("@") and "@" in spec[1:]:
                name = "@" + spec[1:].rsplit("@", 1)[0]
            current = name
    return sorted(set(packages))


def wasm_js_modules() -> set[str]:
    modules = set()
    source_dir = ROOT / "composeApp/src/wasmJsMain/kotlin"
    if source_dir.is_dir():
        pattern = re.compile(r'@JsModule\(\s*"([^"]+)"\s*\)')
        for path in source_dir.rglob("*.kt"):
            for match in pattern.finditer(path.read_text(encoding="utf-8", errors="replace")):
                modules.add(match.group(1))
    return modules


def klib_string_table(data: bytes) -> set[str]:
    strings: set[str] = set()
    try:
        import struct
        if len(data) < 8:
            return strings
        chunk_count = struct.unpack(">I", data[:4])[0]
        if chunk_count == 0 or 4 + 4 * chunk_count > len(data):
            return strings
        sizes = struct.unpack(f">{chunk_count}I", data[4:4 + 4 * chunk_count])
        position = 4 + 4 * chunk_count
        for size in sizes:
            end = position + size
            if end > len(data):
                break
            chunk = data[position:end]
            position = end
            if len(chunk) < 4:
                continue
            count = struct.unpack(">I", chunk[:4])[0]
            header = 4 + 4 * count
            if header > len(chunk):
                continue
            lengths = struct.unpack(f">{count}I", chunk[4:header])
            cursor = header
            for length in lengths:
                if cursor + length > len(chunk):
                    break
                strings.add(chunk[cursor:cursor + length].decode("utf-8", "replace"))
                cursor += length
    except Exception:
        return strings
    return strings


def klib_imports(artifact_paths: list[str], lock_packages: set[str]) -> set[str]:
    found = set()
    for raw in artifact_paths:
        path = Path(raw)
        if path.suffix.lower() != ".klib" or not path.is_file():
            continue
        try:
            archive = zipfile.ZipFile(path)
        except zipfile.BadZipFile:
            continue
        with archive:
            names = set(archive.namelist())
            if "default/ir/strings.knt" not in names:
                continue
            try:
                strings = klib_string_table(archive.read("default/ir/strings.knt"))
            except (RuntimeError, zipfile.BadZipFile):
                continue
            if "JsModule" not in strings:
                continue
            found |= (strings & lock_packages)
    return found


def find_node_modules(platform: str) -> Path | None:
    candidates = [
        ROOT / "build/wasm/node_modules",
        ROOT / "build/js/node_modules",
        ROOT / "composeApp/build/js/node_modules",
        ROOT / "composeApp/build/wasm/node_modules",
    ]
    for candidate in candidates:
        if candidate.is_dir():
            return candidate
    return None


def npm_rows(platform: str, artifact_paths: list[str], extras: ExtraStore, store: TextStore,
             missing: list[str], resolved: list[dict]) -> list[dict]:
    lock = ROOT / "kotlin-js-store/wasm/yarn.lock"
    packages = yarn_lock_packages(lock)
    package_names = {name for name, _ in packages}
    imported = wasm_js_modules() | klib_imports(artifact_paths, package_names)
    node_modules = find_node_modules(platform)
    rows = []
    for name, version in packages:
        if name not in imported:
            continue
        resolved.append({"ecosystem": "npm", "name": name, "version": version})
        directory = node_modules / name if node_modules else None
        metadata = {}
        texts: list[bytes] = []
        if directory and directory.is_dir():
            package_json = directory / "package.json"
            if package_json.is_file():
                try:
                    metadata = json.loads(package_json.read_text(encoding="utf-8"))
                except ValueError:
                    metadata = {}
            paths = licence_file_names(directory)
            texts = read_path_texts(paths)
        raw_licence = metadata.get("license") or metadata.get("licenses")
        if isinstance(raw_licence, dict):
            raw_licence = raw_licence.get("type")
        if isinstance(raw_licence, list):
            raw_licence = " OR ".join(str(item) for item in raw_licence)
        licence = display_licence(str(raw_licence) if raw_licence else "")
        if texts and not licence:
            licence = classify_licence(decode_text(texts[0]))
        if not texts:
            entry = extras.lookup("npm", name, licence or None)
            if entry is not None:
                licence = licence or display_licence(entry.get("licence"))
                texts = extras.texts(entry)
            else:
                missing.append(f"npm package {name}@{version}" + (f" ({licence})" if licence else ""))
                continue
        if not licence:
            licence = "See licence text"
        repository = metadata.get("repository")
        if isinstance(repository, dict):
            repository = repository.get("url")
        candidates = [metadata.get("homepage"), repository]
        fallback = f"https://www.npmjs.com/package/{name}"
        rows.append({
            "name": f"{name} {version}",
            "licence": licence,
            "sources": safe_sources(candidates, fallback),
            "texts": [store.add_generated(data) for data in texts],
        })
    return rows


# --- Go ---------------------------------------------------------------------

def playback_gateway_repository() -> Path:
    env = os.environ
    if env.get("VIPTV_PLAYBACK_GATEWAY"):
        return Path(env["VIPTV_PLAYBACK_GATEWAY"])
    for parent in ROOT.parents:
        candidate = parent / "playback-gateway"
        if (candidate / ".git").exists():
            return candidate
    raise SystemExit("playback-gateway clone not found; set VIPTV_PLAYBACK_GATEWAY")


def go_environment() -> dict:
    env = os.environ.copy()
    try:
        pins = json.loads((ROOT / "tools/android-toolchains.json").read_text())
        env.setdefault("GOTOOLCHAIN", "go" + pins["go"])
    except (OSError, ValueError, KeyError):
        env.setdefault("GOTOOLCHAIN", "go1.25.11")
    env["CGO_ENABLED"] = "1"
    env.setdefault("GOMAXPROCS", str(min(8, os.cpu_count() or 1)))
    return env


def go_binary(env: dict) -> str:
    go = env.get("GO") or shutil.which("go")
    if not go:
        raise SystemExit("Go is missing; set GO to a Go 1.25+ executable")
    return go


def go_list_modules(source: Path, command: str, goos: str, goarch: str, env: dict) -> dict[tuple[str, str], dict]:
    run_env = dict(env, GOOS=goos, GOARCH=goarch)
    run_env.setdefault("CGO_ENABLED", "1")
    if goarch == "arm":
        run_env["GOARM"] = "7"
    raw = subprocess.check_output([go_binary(env), "list", "-deps", "-json", f"./cmd/{command}"],
                                  cwd=source, env=run_env, text=True, encoding="utf-8", errors="replace")
    decoder = json.JSONDecoder()
    modules: dict[tuple[str, str], dict] = {}
    position = 0
    while position < len(raw):
        while position < len(raw) and raw[position].isspace():
            position += 1
        if position >= len(raw):
            break
        item, end = decoder.raw_decode(raw, position)
        position = end
        module = item.get("Module")
        if not module or module.get("Main") or not module.get("Path"):
            continue
        if module.get("Replace"):
            replaced = module["Replace"]
            module = {
                "Path": module["Path"],
                "Version": module.get("Version", ""),
                "Dir": replaced.get("Dir") or module.get("Dir", ""),
            }
        modules[(module["Path"], module.get("Version", ""))] = module
    return modules


def go_module_source_url(path: str) -> str:
    base = path
    if base.startswith("github.com/"):
        segments = base.split("/")
        if len(segments) > 3 and re.fullmatch(r"v\d+", segments[3]):
            base = "/".join(segments[:3])
        elif len(segments) >= 3:
            base = "/".join(segments[:3])
    return "https://" + base


def go_rows(platform: str, artifact_paths: list[str], extras: ExtraStore, store: TextStore,
            missing: list[str], resolved: list[dict]) -> list[dict]:
    revision = (ROOT / "TORRENT_RUNTIME_REF").read_text().strip()
    repository = playback_gateway_repository()
    if subprocess.run(["git", "-C", str(repository), "cat-file", "-e", revision + "^{commit}"],
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode != 0:
        subprocess.run(["git", "-C", str(repository), "fetch", "--quiet", "origin", revision], check=True)
    env = go_environment()
    if platform == "desktop":
        system = host_platform.system()
        goos = {"Linux": "linux", "Darwin": "darwin", "Windows": "windows"}[system]
        machine = host_platform.machine().lower()
        if system == "Darwin":
            goarch = "arm64" if machine in ("arm64", "aarch64") else "amd64"
        else:
            goarch = "arm64" if machine in ("arm64", "aarch64") else "amd64"
        jobs = [("torrent-worker", goos, goarch)]
    else:
        jobs = [("torrent-native", "android", "arm64"), ("torrent-native", "android", "arm"), ("torrent-native", "android", "amd64")]
    with tempfile.TemporaryDirectory(prefix="viptv-go-src-") as source_dir:
        import tarfile
        archive = subprocess.check_output(["git", "-C", str(repository), "archive", revision, "torrent-runtime"])
        with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
            tar.extractall(source_dir, filter="data")
        source = Path(source_dir) / "torrent-runtime"
        modules: dict[tuple[str, str], dict] = {}
        for command, goos, goarch in jobs:
            modules.update(go_list_modules(source, command, goos, goarch, env))
        rows = []
        for (path, version), module in sorted(modules.items()):
            resolved.append({"ecosystem": "go", "name": path, "version": version})
            directory = Path(module.get("Dir", "")) if module.get("Dir") else None
            texts: list[bytes] = []
            if directory and directory.is_dir():
                texts = read_path_texts(licence_file_names(directory))
            licence = ""
            for data in texts:
                mapped = classify_licence(decode_text(data))
                if mapped:
                    licence = mapped
                    break
            if not texts:
                entry = extras.lookup("go", path, licence or None)
                if entry is not None:
                    licence = licence or display_licence(entry.get("licence"))
                    texts = extras.texts(entry)
                else:
                    missing.append(f"Go module {path} {version}" + (f" ({licence})" if licence else ""))
                    continue
            if not licence:
                entry = extras.lookup("go", path, None)
                if entry is not None and display_licence(entry.get("licence")):
                    licence = display_licence(entry.get("licence"))
            if not licence:
                licence = "See licence text"
            rows.append({
                "name": f"{path} {version}",
                "licence": licence,
                "sources": [go_module_source_url(path)],
                "texts": [store.add_generated(data) for data in texts],
            })
    return rows


# --- Native desktop runtime -------------------------------------------------

LINUX_RUNTIME = {
    "mpv": ("mpv", "GNU General Public License v2", "https://github.com/mpv-player/mpv",
            ["licenses/mpv/LICENSE.GPL", "licenses/mpv/LICENSE.LGPL", "licenses/mpv/NOTICE.txt"]),
    "ffmpeg": ("FFmpeg", "GNU General Public License v2", "https://ffmpeg.org", ["licenses/desktop/ffmpeg.txt"]),
    "libass": ("libass", "ISC License", "https://github.com/libass/libass", ["licenses/libass.txt"]),
    "harfbuzz": ("HarfBuzz", "Old MIT License", "https://github.com/harfbuzz/harfbuzz", ["licenses/harfbuzz.txt"]),
    "zimg": ("zimg", "WTFPL", "https://github.com/sekrit-twc/zimg", ["licenses/desktop/zimg.txt"]),
    "libplacebo": ("libplacebo", "GNU Lesser General Public License v2.1", "https://github.com/haasn/libplacebo", ["licenses/desktop/libplacebo.txt"]),
    "dav1d": ("dav1d", "BSD 2-Clause License", "https://code.videolan.org/videolan/dav1d", ["licenses/desktop/dav1d.txt"]),
    "libunibreak": ("libunibreak", "zlib License", "https://github.com/adah1972/libunibreak", ["licenses/libunibreak.txt"]),
    "libxml2": ("libxml2", "MIT License", "https://gitlab.gnome.org/GNOME/libxml2", ["licenses/desktop/libxml2.txt"]),
}

RUNTIME_COMMON_TEXTS = {
    "freetype": ["licenses/freetype.txt"],
    "fribidi": ["licenses/fribidi.txt"],
    "harfbuzz": ["licenses/harfbuzz.txt"],
    "libass": ["licenses/libass.txt"],
    "libunibreak": ["licenses/libunibreak.txt"],
    "libxml2": ["licenses/desktop/libxml2.txt"],
    "zimg": ["licenses/desktop/zimg.txt"],
    "dav1d": ["licenses/desktop/dav1d.txt"],
    "libplacebo": ["licenses/desktop/libplacebo.txt"],
    "ffmpeg": ["licenses/desktop/ffmpeg.txt"],
    "mpv": ["licenses/mpv/LICENSE.GPL", "licenses/mpv/LICENSE.LGPL", "licenses/mpv/NOTICE.txt"],
}

RUNTIME_LABELS = {
    "freetype": "FreeType", "fribidi": "FriBidi", "harfbuzz": "HarfBuzz", "libunibreak": "libunibreak",
    "libpng": "libpng", "libxml2": "libxml2", "libass": "libass", "aribb24": "aribb24", "uchardet": "uchardet",
    "zimg": "zimg", "dav1d": "dav1d", "openssl": "OpenSSL", "ffmpeg": "FFmpeg", "libplacebo": "libplacebo",
    "mpv": "mpv",
}


def host_os_prefix() -> str:
    return {"Linux": "linux", "Darwin": "darwin", "Windows": "win32"}[host_platform.system()]


def host_runtime_dir() -> Path:
    system = host_platform.system()
    prefix = {"Linux": "linux", "Darwin": "darwin", "Windows": "win32"}[system]
    machine = host_platform.machine().lower()
    arch = "aarch64" if machine in ("arm64", "aarch64") else "x86-64"
    configured = os.environ.get("VIPTV_MPV_RUNTIME_DIR")
    if configured:
        return Path(configured)
    build = ROOT / "composeApp/build/mpvResources/mpv-runtime" / f"{prefix}-{arch}"
    if build.is_dir():
        return build
    restored = ROOT / f"composeApp/build/processedResources/desktop/main/mpv-runtime/{prefix}-{arch}"
    if restored.is_dir():
        return restored
    return build


def desktop_runtime_rows(platform: str, extras: ExtraStore, store: TextStore,
                         missing: list[str], resolved: list[dict]) -> list[dict]:
    runtime = host_runtime_dir()
    system = host_platform.system()
    manifest_path = runtime / "manifest.json"
    rows = []
    if system == "Linux":
        source_versions = []
        if manifest_path.is_file():
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            source_versions = manifest.get("source_versions", [])
        versions = {}
        line_re = re.compile(r"(?i)^\s*(mpv|ffmpeg|libass|harfbuzz|zimg|libplacebo|dav1d|libunibreak|libxml2)\b(?:\s+version:)?\s+v?([0-9][^\s]*)")
        for line in source_versions:
            match = line_re.search(line)
            if match:
                versions.setdefault(match.group(1).lower(), match.group(2).rstrip(".,)"))
        pins = {}
        pins_file = ROOT / "tools/linux-mpv/pins.env"
        if pins_file.is_file():
            for line in pins_file.read_text().splitlines():
                if "=" in line and not line.startswith("#"):
                    key, value = line.split("=", 1)
                    pins[key] = value
        for key, (label, licence, source, texts) in LINUX_RUNTIME.items():
            version = versions.get(key) or pins.get(key.upper() + "_VERSION", "")
            if not version:
                missing.append(f"desktop native runtime {label}: no version in the packaged manifest")
                continue
            resolved.append({"ecosystem": "native", "name": label, "version": version})
            rows.append({
                "name": f"{label} {version}",
                "licence": licence,
                "sources": [source],
                "texts": list(texts),
            })
        return rows
    if not manifest_path.is_file():
        missing.append(f"desktop packaged runtime manifest missing: {manifest_path.relative_to(ROOT)}")
        return rows
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    components = manifest.get("components")
    if not components:
        missing.append("desktop packaged runtime manifest has no component licence metadata; rebuild tools/build_mpv.py")
        return rows
    for component in sorted(components, key=lambda item: str(item.get("label") or item.get("name", "")).lower()):
        raw_name = str(component.get("name", ""))
        label = component.get("label") or RUNTIME_LABELS.get(raw_name, raw_name)
        if label.startswith("mingw-w64-ucrt-x86_64-"):
            label = label[len("mingw-w64-ucrt-x86_64-"):]
        version = str(component.get("version", ""))
        licence = display_licence(component.get("licence") or component.get("licenses"))
        source = component.get("source") or component.get("url") or ""
        texts: list[bytes] = []
        for filename in component.get("license_files", []):
            path = runtime / filename
            if path.is_file():
                texts.extend(read_path_texts([path]))
        common_paths = RUNTIME_COMMON_TEXTS.get(label.lower())
        if common_paths and not texts:
            resolved.append({"ecosystem": "native", "name": label, "version": version})
            rows.append({
                "name": f"{label} {version}",
                "licence": licence or "See licence text",
                "sources": safe_sources([source], "https://github.com/viptv-org/app"),
                "texts": list(common_paths),
            })
            continue
        if not texts:
            runtime_ecosystem = "runtime-" + host_os_prefix()
            entry = extras.lookup_name(runtime_ecosystem, label)
            if entry is not None:
                licence = display_licence(entry.get("licence")) or licence
                texts = extras.texts(entry)
            else:
                missing.append(f"desktop runtime component {label} {version}" + (f" ({licence})" if licence else ""))
                continue
        if not licence:
            for data in texts:
                mapped = classify_licence(decode_text(data))
                if mapped:
                    licence = mapped
                    break
        if not licence:
            licence = "See licence text"
        if not version:
            missing.append(f"desktop runtime component {label}: no version in the packaged manifest")
            continue
        resolved.append({"ecosystem": "native", "name": label, "version": version})
        rows.append({
            "name": f"{label} {version}",
            "licence": licence,
            "sources": safe_sources([source], "https://github.com/viptv-org/app"),
            "texts": [store.add_generated(data) for data in texts],
        })
    return rows


# --- Driver -----------------------------------------------------------------

def build_platform(platform: str, artifact_paths: list[str]) -> tuple[list[dict], ExtraStore, TextStore, list[dict], list[str]]:
    extras = ExtraStore()
    store = TextStore()
    missing: list[str] = []
    resolved: list[dict] = []
    rows: list[dict] = []
    rows += maven_rows(artifact_paths, platform, extras, store, missing, resolved)
    if platform in ("desktop", "android"):
        env = cargo_environment()
        features = ("vsources-runtime,live-runtime,os-secrets" if platform == "desktop"
                    else json.loads((ROOT / "tools/android-toolchains.json").read_text())["engine-features"])
        targets = ([host_triple()] if platform == "desktop"
                   else ["armv7-linux-androideabi", "aarch64-linux-android", "x86_64-linux-android"])
        rows += cargo_tree_rows(features, targets, env, platform, extras, store, missing, resolved)
        rows += go_rows(platform, artifact_paths, extras, store, missing, resolved)
    if platform == "web":
        rows += npm_rows(platform, artifact_paths, extras, store, missing, resolved)
    if platform == "desktop":
        rows += desktop_runtime_rows(platform, extras, store, missing, resolved)
    rows.sort(key=lambda row: row["name"].lower())
    return rows, extras, store, resolved, missing


def write_output(platform: str, out: Path, rows: list[dict], store: TextStore, extras: ExtraStore, resolved: list[dict]):
    if out.exists():
        shutil.rmtree(out)
    (out / "kotlin").mkdir(parents=True, exist_ok=True)
    source = [
        "package org.viptv.app.features.settings",
        "",
        "internal actual fun generatedLicenceWorks(): List<LicenceWork> = listOf(",
    ]
    for row in rows:
        sources = ", ".join(kotlin_string(item) for item in row["sources"])
        texts = ", ".join(kotlin_string(item) for item in row["texts"])
        source.append(
            f"    LicenceWork({kotlin_string(row['name'])}, {kotlin_string(row['licence'])}, listOf({sources}), listOf({texts})),"
        )
    source.append(")")
    source.append("")
    (out / "kotlin/GeneratedLicenceWorks.kt").write_text("\n".join(source), encoding="utf-8")
    for digest, data in sorted(store.texts.items()):
        target = out / "resources/files/licenses/generated" / f"{digest}.txt"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    report = {
        "platform": platform,
        "host": host_os_prefix(),
        "rows": rows,
        "usedExtra": sorted(extras.used),
        "resolved": sorted(resolved, key=lambda item: (item["ecosystem"], item["name"], item["version"])),
    }
    (out / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


def check_reports(directory: Path, marker: Path, validate: bool = True):
    extras = ExtraStore()
    used: set[str] = set()
    platforms = []
    reports = {}
    for report_path in sorted(directory.glob("*/report.json")):
        report = json.loads(report_path.read_text(encoding="utf-8"))
        platform = report.get("platform", report_path.parent.name)
        reports[platform] = report
        platforms.append(platform)
        used.update(report.get("usedExtra", []))
    if validate:
        expected_platforms = {"android", "desktop", "ios", "web"}
        if set(reports) != expected_platforms:
            raise SystemExit(f"Licence reports cover {sorted(reports)}, expected {sorted(expected_platforms)}")
        for platform, report in sorted(reports.items()):
            rows = report.get("rows", [])
            resolved = report.get("resolved", [])
            expected_names = sorted(f"{item['name']} {item['version']}" for item in resolved)
            names = [row["name"] for row in rows]
            if sorted(names) != expected_names:
                raise SystemExit(f"{platform}: generated rows differ from resolved dependencies")
            if len(set(names)) != len(names):
                raise SystemExit(f"{platform}: duplicate licence rows")
            for row in rows:
                if not row.get("licence") or not row.get("texts"):
                    raise SystemExit(f"{platform}: row {row.get('name')} has no licence or text")
                sources = row.get("sources") or []
                if not sources or any(not source.startswith("https://") for source in sources):
                    raise SystemExit(f"{platform}: row {row.get('name')} has no public source address")
                for text in row["texts"]:
                    if text.startswith("licenses/generated/"):
                        path = directory / platform / "resources/files" / text
                    else:
                        path = ROOT / "composeApp/src/commonMain/composeResources/files" / text
                    if not path.is_file() or path.stat().st_size < 40:
                        raise SystemExit(f"{platform}: row {row['name']} text is missing: {text}")
            lowered = [name.lower() for name in names]
            for bad in ("junit", "robolectric", "kotlin-test", "coroutines-test"):
                if any(bad in name for name in lowered):
                    raise SystemExit(f"{platform}: test-only dependency in the licence list: {bad}")
            ecosystems = {item["ecosystem"] for item in resolved}
            if platform in ("android", "desktop"):
                if not any(name.startswith("github.com/anacrolix/torrent ") for name in names):
                    raise SystemExit(f"{platform}: linked Go torrent module missing")
                if "npm" in ecosystems:
                    raise SystemExit(f"{platform}: npm package in a native licence list")
            if platform == "android" and not any(name.startswith("androidx.media3:media3-exoplayer ") for name in names):
                raise SystemExit("android: Media3 runtime dependency missing")
            if platform == "desktop" and not any(name.startswith("mpv ") for name in names):
                raise SystemExit("desktop: packaged mpv runtime row missing")
            if platform == "web":
                if not any(name.startswith("hls.js ") for name in names) or not any(name.startswith("@js-joda/core ") for name in names):
                    raise SystemExit("web: npm rows hls.js and @js-joda/core are required")
                if any(name.startswith("ws ") for name in names):
                    raise SystemExit("web: unused npm package ws appears in the list")
                if ecosystems & {"rust", "go"}:
                    raise SystemExit("web: Rust or Go rows in the web licence list")
            if platform == "ios" and ecosystems != {"kotlin"}:
                raise SystemExit("ios: only Kotlin/Java rows belong to the iOS list")
    hosts = {report.get("host") for report in reports.values() if report.get("host")}
    unused = []
    for entry_id in sorted(set(extras.entries) - used):
        platforms = extras.entries[entry_id].get("platforms")
        if platforms and not (set(platforms) & hosts):
            continue
        unused.append(entry_id)
    if unused:
        details = []
        for entry_id in unused:
            entry = extras.entries[entry_id]
            details.append(f"{entry_id} ({entry.get('ecosystem')} {entry.get('name')}, {entry.get('licence')})")
        raise SystemExit("Added licence texts no longer belong to any bundled library:\n  - " + "\n  - ".join(details))
    marker.parent.mkdir(parents=True, exist_ok=True)
    marker.write_text("checked " + ", ".join(platforms) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform", choices=["android", "desktop", "ios", "web"])
    parser.add_argument("--artifacts", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--check-reports", type=Path)
    parser.add_argument("--marker", type=Path)
    args = parser.parse_args()
    if args.check_reports:
        check_reports(args.check_reports, args.marker)
        return
    if not args.platform or not args.out:
        parser.error("--platform and --out are required")
    artifacts = []
    if args.artifacts and args.artifacts.is_file():
        raw = args.artifacts.read_text(encoding="utf-8")
        if raw.strip():
            artifacts = json.loads(raw)
    rows, extras, store, resolved, missing = build_platform(args.platform, artifacts)
    if missing:
        lines = "\n".join(f"  - {item}" for item in sorted(set(missing)))
        raise SystemExit(f"Bundled libraries have no licence text ({args.platform}):\n{lines}\n"
                         "Add the text under licenses/extra/ and an entry in licenses/extra/index.json.")
    write_output(args.platform, args.out, rows, store, extras, resolved)


if __name__ == "__main__":
    main()
