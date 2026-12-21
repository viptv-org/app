#!/usr/bin/env python3
"""Build the Linux .deb or Windows .msi from the app image with jpackage resource overrides."""
import argparse
import re
from pathlib import Path
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
PACKAGE_NAME = "VIPTV"
UPGRADE_UUID = "a5a940a6-54e6-45e7-b1b0-ee0842d07620"


def app_version(app_image):
    for config in sorted(app_image.rglob("*.cfg")):
        match = re.search(r"-Dviptv\.version\.code=(\d+)", config.read_text(errors="replace"))
        if match:
            return f"0.1.{int(match.group(1)) - 1000}"
    raise SystemExit(f"{app_image} has no -Dviptv.version.code; build it with createDistributable")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--os", choices=("linux", "windows"), required=True)
    parser.add_argument("--app-image", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, default=None)
    args = parser.parse_args()
    system = platform.system()
    if args.os == "linux" and system != "Linux":
        parser.error("Linux packaging runs on Linux")
    if args.os == "windows" and system != "Windows":
        parser.error("Windows packaging runs on Windows")
    app_image = args.app_image.resolve()
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    version = app_version(app_image)
    java_home = args.java_home or Path(shutil.which("jpackage") or "/usr/bin/jpackage").resolve().parents[1]
    jpackage = str(java_home / "bin" / ("jpackage.exe" if system == "Windows" else "jpackage"))
    if args.os == "linux":
        for stale in output.glob("viptv-experiment_*.deb"):
            stale.unlink()
        command = [
            jpackage, "--type", "deb", "--app-image", str(app_image), "--dest", str(output),
            "--name", PACKAGE_NAME, "--app-version", version,
            "--linux-package-name", "viptv-experiment", "--linux-shortcut",
            "--linux-menu-group", "AudioVideo;Video;Player", "--linux-app-category", "video",
            "--icon", str(ROOT / "composeApp/src/desktopMain/resources/viptv-app-icon-256.png"),
            "--resource-dir", str(ROOT / "packaging/linux"),
        ]
    else:
        for stale in output.glob(f"{PACKAGE_NAME}-*.msi"):
            stale.unlink()
        command = [
            jpackage, "--type", "msi", "--app-image", str(app_image), "--dest", str(output),
            "--name", PACKAGE_NAME, "--app-version", version,
            "--win-menu", "--win-menu-group", PACKAGE_NAME, "--win-shortcut",
            "--win-per-user-install", "--win-upgrade-uuid", UPGRADE_UUID,
            "--icon", str(ROOT / "composeApp/src/desktopMain/resources/viptv-app-icon.ico"),
            "--resource-dir", str(ROOT / "packaging/windows"),
        ]
    with (output / "jpackage.log").open("w") as log:
        result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT)
    if result.returncode:
        sys.stderr.write((output / "jpackage.log").read_text(errors="replace"))
        raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
