"""Content-hashed local cache for desktop native build outputs shared across worktrees."""
from pathlib import Path
import hashlib
import json
import os
import shutil
import tempfile


def cache_root():
    override = os.environ.get("VIPTV_NATIVE_CACHE_DIR", "").strip()
    if override:
        return Path(override)
    if os.environ.get("VIPTV_NATIVE_CACHE", "").strip().lower() in ("0", "false", "off"):
        return None
    if os.environ.get("CI", "").strip().lower() in ("1", "true"):
        return None
    gradle_home = os.environ.get("GRADLE_USER_HOME", "").strip()
    if gradle_home:
        return Path(gradle_home) / "viptv-native-cache"
    xdg = os.environ.get("XDG_CACHE_HOME", "").strip()
    base = Path(xdg) if xdg else Path.home() / ".cache"
    return base / "viptv-native-cache"


def file_sha256(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def compute_key(component, payload):
    raw = json.dumps({"schema": 1, "component": component, **payload}, sort_keys=True).encode()
    return hashlib.sha256(raw).hexdigest()


def inventory(directory):
    base = Path(directory)
    files = {}
    for path in sorted(base.rglob("*")):
        if path.is_file() and path.name != ".viptv-cache-manifest.json":
            files[path.relative_to(base).as_posix()] = file_sha256(path)
    return files


def restore(component, key, target_dir):
    root = cache_root()
    if root is None:
        return False
    entry = root / component / key
    manifest_path = entry / ".viptv-cache-manifest.json"
    if not manifest_path.is_file():
        return False
    try:
        manifest = json.loads(manifest_path.read_text())
        if manifest.get("schema") != 1 or manifest.get("component") != component or manifest.get("key") != key:
            return False
        expected = manifest.get("files")
        if not isinstance(expected, dict) or not expected:
            return False
        for rel, digest in expected.items():
            rel_path = Path(rel)
            if rel_path.is_absolute() or ".." in rel_path.parts:
                return False
            src = entry / rel_path
            if not src.is_file() or file_sha256(src) != digest:
                return False
        target = Path(target_dir)
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix=".viptv-restore-", dir=target.parent) as temporary:
            stage = Path(temporary) / "out"
            stage.mkdir()
            for rel in expected:
                dst = stage / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(entry / rel, dst)
            if target.exists():
                shutil.rmtree(target)
            stage.rename(target)
        return True
    except (OSError, ValueError, TypeError, KeyError):
        return False


def store(component, key, source_dir):
    root = cache_root()
    if root is None:
        return
    bucket = root / component
    entry = bucket / key
    if (entry / ".viptv-cache-manifest.json").is_file():
        return
    try:
        bucket.mkdir(parents=True, exist_ok=True)
        source = Path(source_dir)
        files = inventory(source)
        if not files:
            return
        tmp = Path(tempfile.mkdtemp(prefix=f".tmp-{key[:12]}-", dir=bucket))
        try:
            for rel in files:
                dst = tmp / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(source / rel, dst)
            manifest = {"schema": 1, "component": component, "key": key, "files": files}
            (tmp / ".viptv-cache-manifest.json").write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n")
            try:
                tmp.rename(entry)
                tmp = None
            except OSError:
                pass
        finally:
            if tmp is not None and tmp.exists():
                shutil.rmtree(tmp, ignore_errors=True)
    except OSError:
        pass
