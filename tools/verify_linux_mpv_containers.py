#!/usr/bin/env python3
"""Load and play a fixture with the portable Linux mpv runtime in older distribution containers."""
import argparse
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_linux_mpv_runtime import ROOT, docker_command

DEFAULT_IMAGES = ("ubuntu:22.04", "debian:12", "fedora:42")
APT_IMAGES = ("ubuntu", "debian")
INSTALL = {
    "apt": "apt-get update -qq && apt-get install -y -qq --no-install-recommends "
           "libasound2 libgnutls30 libva2 libva-drm2 libva-x11-2 libvdpau1 libdrm2",
    "dnf": "dnf install -y -q alsa-lib gnutls libva libdrm libvdpau",
}


def verify(base: list, image: str, runtime: Path, probe: Path, fixture: Path) -> str:
    family = "apt" if image.startswith(APT_IMAGES) else "dnf"
    script = f"{INSTALL[family]} && /probe/smoke-probe /runtime /fixture.mp4"
    command = base + [
        "run", "--rm",
        "-v", f"{runtime}:/runtime:ro",
        "-v", f"{probe}:/probe/smoke-probe:ro",
        "-v", f"{fixture}:/fixture.mp4:ro",
        image, "bash", "-c", script,
    ]
    result = subprocess.run(command, text=True, capture_output=True)
    if result.returncode != 0:
        print(result.stdout, end="")
        print(result.stderr, end="", file=sys.stderr)
        raise SystemExit(f"{image}: mpv runtime smoke failed (exit {result.returncode})")
    return result.stdout.strip().splitlines()[-1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--fixture", type=Path, default=ROOT / "tools/linux-mpv/fixture.mp4")
    parser.add_argument("--image", action="append", dest="images")
    args = parser.parse_args()
    base = docker_command()
    for image in args.images or DEFAULT_IMAGES:
        output = verify(base, image, args.runtime.resolve(), args.probe.resolve(), args.fixture.resolve())
        print(f"{image}: {output}")


if __name__ == "__main__":
    main()
