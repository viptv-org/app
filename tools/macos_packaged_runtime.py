"""Extract the macOS mpv runtime a packaged app carries and check it against the build input."""
from pathlib import Path
import hashlib
import json
import zipfile

PREFIX = "mpv-runtime/darwin-aarch64/"


def bundle(app):
    app = Path(app)
    if app.suffix == ".app":
        return app
    bundles = sorted(path for path in app.glob("*.app") if path.is_dir())
    assert len(bundles) == 1, f"Expected one app bundle in {app}, found {len(bundles)}"
    return bundles[0]


def extract(app, destination, build_runtime=None):
    app = bundle(app)
    jars = list(app.rglob("composeApp-desktop-*.jar"))
    assert len(jars) == 1, f"Expected one app jar, found {len(jars)}"
    target = Path(destination) / "runtime"
    target.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jars[0]) as archive:
        entries = {name[len(PREFIX):] for name in archive.namelist()
                   if name.startswith(PREFIX) and not name.endswith("/")}
        manifest = json.loads(archive.read(PREFIX + "manifest.json"))
        expected = set(manifest["files"]) | {"manifest.json"}
        assert entries == expected, (sorted(entries - expected), sorted(expected - entries))
        for name, digest in manifest["files"].items():
            data = archive.read(PREFIX + name)
            assert hashlib.sha256(data).hexdigest() == digest, f"Packaged {name} differs from its manifest"
            if build_runtime is not None and (Path(build_runtime) / "lib" / name).is_file():
                assert (Path(build_runtime) / "lib" / name).read_bytes() == data, f"Packaged {name} differs from the build input"
            output = target / name
            output.write_bytes(data)
            if name.endswith(".dylib"):
                output.chmod(0o755)
        (target / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    return target, manifest
