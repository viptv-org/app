#!/usr/bin/env python3
"""Build the portable Linux x86-64 libmpv runtime in the pinned Debian bullseye container."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
IMAGE = "viptv-linux-mpv:local"


def cache_key() -> str:
    recipe = ROOT / "tools/linux-mpv"
    inputs = [path for path in recipe.iterdir() if path.is_file()] + list((ROOT / "native/mpv").glob("[LN]*"))
    digest = hashlib.sha256()
    for path in sorted(inputs):
        digest.update(f"{path.relative_to(ROOT)} {hashlib.sha256(path.read_bytes()).hexdigest()}\n".encode())
    return f"linux-mpv-runtime-v2-{digest.hexdigest()}"


def docker_command() -> list:
    if not shutil.which("docker"):
        raise SystemExit("docker is required to build the portable Linux mpv runtime")
    for base in (["docker"], ["sudo", "-n", "docker"]):
        try:
            subprocess.run(base + ["info"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           check=True, timeout=30)
            return base
        except (OSError, subprocess.SubprocessError):
            continue
    raise SystemExit("docker daemon is not reachable with or without sudo")


def build_image(base: list, tag: str = IMAGE) -> None:
    subprocess.run(base + ["build", "-t", tag, str(ROOT / "tools/linux-mpv")], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="New runtime directory")
    parser.add_argument("--print-cache-key", action="store_true", help="Print the key of everything the build reads")
    parser.add_argument("--probe", type=Path, help="Optional output path for the smoke probe binary")
    parser.add_argument("--cache", type=Path, help="Optional persistent source archive cache")
    parser.add_argument("--jobs", type=int, default=int(os.environ.get("JOBS", "4")))
    args = parser.parse_args()
    if args.print_cache_key:
        print(cache_key())
        return
    if not args.output:
        parser.error("--output is required")
    output = args.output.resolve()
    if output.exists():
        parser.error("--output must not already exist")
    output.parent.mkdir(parents=True, exist_ok=True)
    base = docker_command()
    build_image(base)
    with tempfile.TemporaryDirectory(prefix=".linux-mpv-", dir=output.parent) as temporary:
        stage = Path(temporary) / "runtime"
        stage.mkdir()
        cache = args.cache.resolve() if args.cache else Path(temporary) / "cache"
        cache.mkdir(parents=True, exist_ok=True)
        probe_dir = None
        probe_stage = None
        if args.probe:
            probe_stage = Path(temporary) / "probe"
            probe_stage.mkdir()
            probe_dir = "/probe"
            probe_target = args.probe.resolve()
            probe_target.parent.mkdir(parents=True, exist_ok=True)
        command = base + [
            "run", "--rm", "--user", f"{os.getuid()}:{os.getgid()}", "-e", "HOME=/tmp",
            "-e", f"JOBS={args.jobs}",
            "-v", f"{stage}:/out",
            "-v", f"{cache}:/cache",
            "-v", f"{ROOT / 'native/mpv'}:/licenses:ro",
        ]
        if probe_stage:
            command += ["-v", f"{probe_stage}:/probe", "-e", "PROBE_DIR=/probe"]
        command += [IMAGE, "bash", "/opt/viptv-linux-mpv/build.sh"]
        subprocess.run(command, check=True)
        if not (stage / "manifest.json").is_file():
            raise SystemExit("the container build produced no runtime manifest")
        if probe_stage:
            shutil.move(str(probe_stage / "smoke-probe"), str(probe_target))
            probe_target.chmod(0o755)
        stage.rename(output)
    print(f"Built portable Linux mpv runtime: {output}")


if __name__ == "__main__":
    main()
