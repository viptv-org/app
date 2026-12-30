#!/usr/bin/env python3
"""Install the .deb in clean distributions and play the fixture with its packaged mpv.

The desktop scenario also loads GTK and GIO after mpv, on a GLib newer than the build machine's.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_linux_mpv_runtime import ROOT, docker_command

DESKTOP = "xvfb xauth dbus gvfs gvfs-backends libgtk-3-0t64"
SCENARIOS = {
    "ubuntu 22.04": ("ubuntu:22.04", "", ""),
    "debian 12": ("debian:12", "", ""),
    "debian 13 desktop": ("debian:13", DESKTOP, "dbus-run-session -- xvfb-run -a env VIPTV_MPV_SMOKE_DESKTOP=1"),
}
SCRIPT = """
set -e
export DEBIAN_FRONTEND=noninteractive
quiet() {{ "$@" >/tmp/log 2>&1 || {{ cat /tmp/log; exit 1; }}; }}
quiet apt-get update -qq
app=/opt/viptv-experiment
if test -f /previous.deb; then
    quiet apt-get install -y -qq --no-install-recommends /previous.deb
    test -f "$app/lib/runtime/lib/server/libjvm.so"
    dpkg --compare-versions "$(dpkg-query -W -f '${{Version}}' viptv-experiment)" lt "$(dpkg-deb -f /package.deb Version)"
fi
quiet apt-get install -y -qq --no-install-recommends /package.deb {extra}
test ! -d "$app/lib/runtime"
test -x "$app/bin/VIPTV-Experiment"
VIPTV_DESKTOP_BUILD_RESULT=/tmp/desktop-build "$app/bin/VIPTV-Experiment"
test "$(tail -1 /tmp/desktop-build)" = linux-x64-deb
dpkg-query -W -f '${{Package}} ${{Version}} ${{Status}}\n' viptv-experiment
launcher=$(find /opt/*/bin -type f -executable -name 'VIPTV' | sort | head -1)
{desktop} timeout 120 env VIPTV_MPV_SMOKE_TEST=/tmp/result VIPTV_MPV_SMOKE_MEDIA=/fixture.mp4 "$launcher"
[ "$(cat /tmp/result)" = verified-mpv-runtime ]
quiet apt-get check
echo "packaged mpv smoke passed"
"""


def run(base: list, name: str, package: Path, previous: Path | None = None) -> tuple:
    image, extra, desktop = SCENARIOS[name]
    previous_mount = ["-v", f"{previous}:/previous.deb:ro"] if previous else []
    result = subprocess.run(
        base + ["run", *previous_mount, "--rm", "-v", f"{package}:/package.deb:ro",
                "-v", f"{ROOT / 'tools/linux-mpv/fixtures/h264-aac.mp4'}:/fixture.mp4:ro",
                image, "bash", "-c", SCRIPT.format(extra=extra, desktop=desktop)],
        text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=900)
    return name, result.returncode, result.stdout


def package_file(value):
    path = Path(value).resolve()
    if not path.is_file():
        raise argparse.ArgumentTypeError(f"{path} is not a package file")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deb", type=package_file, required=True)
    parser.add_argument("--previous-deb", type=package_file, help="Exercise the JVM to native package upgrade")
    parser.add_argument("--scenario", action="append", choices=SCENARIOS)
    args = parser.parse_args()
    base = docker_command()
    failed = []
    with ThreadPoolExecutor(3) as pool:
        for name, code, output in pool.map(lambda item: run(base, item, args.deb, args.previous_deb), args.scenario or SCENARIOS):
            print(f"== {name}: {'passed' if code == 0 else f'failed (exit {code})'}\n{output}", flush=True)
            if code:
                failed.append(name)
    if failed:
        raise SystemExit(f"the .deb failed in: {', '.join(failed)}")


if __name__ == "__main__":
    main()
