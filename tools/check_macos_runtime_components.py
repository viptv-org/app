"""Fail when the built macOS FFmpeg loses a component the players rely on."""
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))

import mpv_runtime_components as components
from mpv_runtime_components import FLAGS, NAME, REQUIRED, names, report

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_FFMPEG = ROOT / "build/mpv-macos/prefix/bin/ffmpeg"


def listing(ffmpeg, kind):
    return components.listing(ffmpeg, kind)


def main():
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ffmpeg", type=Path, default=DEFAULT_FFMPEG)
    args = parser.parse_args()
    if not args.ffmpeg.is_file():
        raise SystemExit(f"Built ffmpeg not found: {args.ffmpeg}")
    failures, _ = components.check(args.ffmpeg, "Darwin")
    if failures:
        print(f"FAIL: {len(failures)} required components are missing from the macOS runtime")
        return 1
    print("PASS: every required decoder, demuxer, protocol, filter and bitstream filter is in the runtime")
    return 0


if __name__ == "__main__":
    sys.exit(main())
