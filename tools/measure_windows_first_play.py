"""Time the packaged Windows app's first mpv play, cold and as an update from the previous build."""
from pathlib import Path
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time


def launcher(app):
    for candidate in (Path(app) / "VIPTV.exe", Path(app) / "VIPTV" / "VIPTV.exe"):
        if candidate.is_file():
            return candidate
    raise SystemExit(f"packaged launcher not found under {app}")


def cached_runtimes(localappdata):
    root = Path(localappdata) / "VIPTV/cache/mpv"
    if not root.is_dir():
        return {}
    return {path.name: {"files": len(list(path.glob("*"))),
                        "bytes": sum(item.stat().st_size for item in path.glob("*") if item.is_file())}
            for path in root.iterdir() if path.is_dir()}


def first_play(app, localappdata):
    result = Path(localappdata).parent / f"result-{time.time_ns()}.txt"
    environment = dict(os.environ)
    environment["LOCALAPPDATA"] = str(localappdata)
    environment["VIPTV_MPV_SMOKE_TEST"] = str(result)
    environment.pop("VIPTV_MPV_SMOKE_MEDIA", None)
    environment.pop("VIPTV_MPV_SMOKE_REPORT", None)
    started = time.monotonic()
    process = subprocess.run([str(launcher(app))], env=environment, capture_output=True, text=True, timeout=600)
    elapsed = time.monotonic() - started
    if process.returncode or not result.is_file() or result.read_text().strip() != "verified-mpv-runtime":
        print(process.stdout)
        print(process.stderr)
        raise SystemExit(f"{launcher(app)} exited {process.returncode} without the mpv smoke result")
    result.unlink(missing_ok=True)
    return elapsed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", type=Path, required=True, help="Packaged app image of this build")
    parser.add_argument("--previous-app", type=Path, help="Packaged app image of the previous build")
    parser.add_argument("--json-out", type=Path)
    args = parser.parse_args()
    report = {}
    work = Path(tempfile.mkdtemp(prefix="viptv-first-play-"))
    if args.previous_app:
        cold = work / "cold-before"
        report["previous_first_play_seconds"] = round(first_play(args.previous_app, cold), 2)
        report["previous_runtime"] = cached_runtimes(cold)
        previous = next(iter(cached_runtimes(cold)), None)
        update = work / "update"
        if previous:
            shutil.copytree(cold / "VIPTV/cache/mpv" / previous, update / "VIPTV/cache/mpv" / previous)
        else:
            update.mkdir(parents=True)
        report["update_seconds"] = round(first_play(args.app, update), 2)
        after = cached_runtimes(update)
        report["update_runtimes"] = after
        report["update_extracted_runtime"] = sorted(set(after) - ({previous} if previous else set()))
        report["update_reused_previous_cache"] = previous is not None and not report["update_extracted_runtime"]
    cold_after = work / "cold-after"
    report["first_play_seconds"] = round(first_play(args.app, cold_after), 2)
    report["runtimes"] = cached_runtimes(cold_after)
    print(f"first play: {report.get('previous_first_play_seconds', 'n/a')}s before, {report['first_play_seconds']}s after; "
          f"update over an existing cache: {report.get('update_seconds', 'n/a')}s "
          f"({report.get('update_runtimes', {})})")
    if report.get("update_reused_previous_cache"):
        print("FAIL: the update reused the previously extracted runtime instead of extracting the new one")
    if report.get("update_extracted_runtime"):
        print(f"update extracted a new runtime cache: {report['update_extracted_runtime']}")
    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(report, indent=2) + "\n")
    if report.get("update_reused_previous_cache"):
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
