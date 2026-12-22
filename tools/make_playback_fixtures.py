"""Regenerate the HEVC, E-AC-3 and PGS fixture the macOS runtime check plays.

Needs an ffmpeg with libx265 and eac3; the output is committed so the check never
needs an encoder. The HLS, DASH, SRT and HDR fixtures live in tools/linux-mpv.
"""
from pathlib import Path
import argparse
import struct
import subprocess

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "tools/playback-fixtures"


def run(command, cwd=None):
    command = ["ffmpeg", "-hide_banner", "-y", *command]
    print("+ " + " ".join(str(part) for part in command), flush=True)
    subprocess.run([str(part) for part in command], cwd=cwd, check=True)


def segment(pts_ms, kind, payload):
    header = b"PG" + struct.pack(">II", int(pts_ms * 90), int(pts_ms * 90)) + bytes([kind]) + len(payload).to_bytes(2, "big")
    return header + payload


def pgs(width, height, colour=(235, 128, 128, 255), start_ms=500, end_ms=2500):
    palette = bytearray([0x01, 0x00])
    palette += bytes([0, 128, 128, 0])
    palette += bytes(colour)
    palette += bytes([0, 128, 128, 0]) * 254

    object_data = bytearray(struct.pack(">HH", width, height))
    for _ in range(height):
        remaining = width
        while remaining:
            run_length = min(remaining, 4095)
            if run_length > 0x3F:
                object_data += bytes([0x00, 0xC0 | (run_length >> 8), run_length & 0xFF, 0x01])
            else:
                object_data += bytes([0x00, 0x80 | run_length, 0x01])
            remaining -= run_length
        object_data += b"\x00\x00"
    object_data += b"\x00\x00"

    pcs_show = struct.pack(">HHHBBBBBHBBHH", width, height, 0x10, 0, 0x00, 0x00, 0x01, 0x01, 0, 0x00, 0x00, 0, 0)
    wds = struct.pack(">BBHHHH", 1, 0, 0, 0, width, height)
    pcs_clear = struct.pack(">HHHBBBBB", width, height, 0x10, 1, 0x00, 0x00, 0x01, 0x00)

    ods = struct.pack(">HBB", 0, 0, 0xC0) + len(object_data).to_bytes(3, "big") + bytes(object_data)
    return b"".join([
        segment(start_ms, 0x16, pcs_show),
        segment(start_ms, 0x17, wds),
        segment(start_ms, 0x14, bytes(palette)),
        segment(start_ms, 0x15, ods),
        segment(start_ms, 0x80, b""),
        segment(end_ms, 0x16, pcs_clear),
        segment(end_ms, 0x80, b""),
    ])


def build(directory):
    directory.mkdir(parents=True, exist_ok=True)
    source = ["-f", "lavfi", "-i", "testsrc2=size=320x180:rate=25", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000"]
    sup = directory / "captions.sup"
    sup.write_bytes(pgs(320, 180))
    video = directory / "video.h265.mkv"
    run([*source, "-t", "4", "-c:v", "libx265", "-preset", "veryfast", "-x265-params", "log-level=error",
         "-pix_fmt", "yuv420p", "-tag:v", "hvc1", "-c:a", "eac3", "-b:a", "96k", video])
    run(["-i", video, "-f", "sup", "-i", sup, "-map", "0:v", "-map", "0:a", "-map", "1:s",
         "-c", "copy", "-metadata:s:s:0", "language=eng", directory / "hevc-eac3-pgs.mkv"])
    for stale in (sup, video):
        stale.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    build(args.output)
    for path in sorted(args.output.rglob("*")):
        if path.is_file():
            print(f"{path.relative_to(ROOT)} {path.stat().st_size}")


if __name__ == "__main__":
    main()