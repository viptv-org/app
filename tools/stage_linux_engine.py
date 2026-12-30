"""Strip the Linux engine only inside the Native Image input jar."""
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

RESOURCE = Path("linux-x86-64/libviptv_core.so")


def release_engine(original, directory):
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / original.name
    subprocess.run(["strip", "--strip-unneeded", "-o", target, original], check=True)
    before, after = (subprocess.check_output(["nm", "-D", "--defined-only", file]) for file in (original, target))
    if not before or before != after:
        raise ValueError("Stripping changed the desktop engine's exported symbols")
    return target


def stage(archive, jar):
    original = archive.parent.parent / "nativeResources" / RESOURCE
    with tempfile.TemporaryDirectory(dir=archive.parent) as scratch:
        stripped = release_engine(original, Path(scratch) / RESOURCE.parent)
        with zipfile.ZipFile(archive) as source:
            current = source.read(RESOURCE.as_posix())
        if current == stripped.read_bytes():
            return
        if current != original.read_bytes():
            raise ValueError("The native input jar contains a different Rust engine")
        subprocess.run([jar, "--update", "--file", archive, "-C", scratch, RESOURCE], check=True)
        print(f"Stripped Linux engine: {len(current):,} to {stripped.stat().st_size:,} bytes")


if __name__ == "__main__":
    stage(Path(sys.argv[1]).resolve(), sys.argv[2])
