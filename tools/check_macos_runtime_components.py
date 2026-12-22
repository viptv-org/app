"""Fail when the built macOS FFmpeg loses a component the players rely on."""
from pathlib import Path
import argparse
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_FFMPEG = ROOT / "build/mpv-macos/prefix/bin/ffmpeg"

REQUIRED = {
    "decoders": (
        "h264", "hevc", "av1", "vp9", "vp8", "mpeg2video", "mpeg1video", "mpeg4", "vc1", "mjpeg",
        "aac", "ac3", "eac3", "dca", "truehd", "mlp", "flac", "opus", "vorbis", "mp3", "mp2",
        "pcm_s16le", "pcm_s24le", "pcm_f32le", "alac",
        "ass", "ssa", "subrip", "webvtt", "mov_text", "dvb_subtitle", "dvd_subtitle",
        "hdmv_pgs_subtitle", "dvb_teletext", "eia_608", "libaribb24",
    ),
    "demuxers": (
        "hls", "dash", "mpegts", "matroska", "mov", "mp4", "mpeg", "avi", "flv", "asf", "ogg", "wav",
        "mp3", "aac", "flac", "srt", "webvtt", "ass", "sup", "image2", "h264", "hevc",
    ),
    "protocols": (
        "file", "http", "https", "tcp", "tls", "crypto", "data", "cache", "pipe", "concat", "udp", "rtp", "rtmp",
    ),
    "filters": (
        "scale", "format", "crop", "pad", "fps", "setpts", "asetpts", "aresample", "anull", "atempo", "volume",
        "aformat", "null", "zscale", "tonemap", "yadif", "bwdif", "deinterlace", "hwdownload", "hwupload",
        "transpose", "overlay", "select",
    ),
    "bsfs": (
        "h264_mp4toannexb", "hevc_mp4toannexb", "aac_adtstoasc", "extract_extradata", "null",
        "vp9_superframe", "dca_core",
    ),
}

FLAGS = {
    "decoders": "-decoders",
    "demuxers": "-demuxers",
    "protocols": "-protocols",
    "filters": "-filters",
    "bsfs": "-bsfs",
}

NAME = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.-]*$")


def names(output):
    found = set()
    for line in output.splitlines():
        stripped = line.strip()
        parts = stripped.split()
        if not parts or stripped.endswith(":"):
            continue
        if len(parts) == 1:
            candidate = parts[0]
        elif parts[1] == "=" or parts[1].startswith("="):
            continue
        else:
            candidate = parts[1]
        for alias in candidate.split(","):
            if NAME.match(alias):
                found.add(alias)
    return found


def listing(ffmpeg, kind):
    output = subprocess.run([str(ffmpeg), "-hide_banner", "-nostdin", FLAGS[kind]],
                            capture_output=True, text=True, check=True)
    return names(output.stdout + output.stderr)


def report(label, required, found):
    missing = sorted(name for name in required if name not in found)
    print(f"{label}: {len(required)} required, {len(found)} enabled, {len(missing)} missing")
    for name in missing:
        print(f"  MISSING {name}")
    return missing


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ffmpeg", type=Path, default=DEFAULT_FFMPEG)
    args = parser.parse_args()
    if not args.ffmpeg.is_file():
        raise SystemExit(f"Built ffmpeg not found: {args.ffmpeg}")
    failures = []
    for kind, required in REQUIRED.items():
        failures += report(kind, required, listing(args.ffmpeg, kind))
    if failures:
        print(f"FAIL: {len(failures)} required components are missing from the macOS runtime")
        return 1
    print("PASS: every required decoder, demuxer, protocol, filter and bitstream filter is in the runtime")
    return 0


if __name__ == "__main__":
    sys.exit(main())
