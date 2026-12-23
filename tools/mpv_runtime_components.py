"""The decoders, demuxers, protocols, filters and bitstream filters every bundled mpv runtime must keep.

One list for Windows, macOS and Linux: a runtime that drops an entry plays fewer
formats than the others. Platform sections add what only that build compiles in.
"""
from pathlib import Path
import re
import subprocess
import sys

REQUIRED = {
    "decoders": (
        "h264", "hevc", "av1", "vp9", "vp8", "mpeg2video", "mpeg1video", "mpeg4", "vc1", "mjpeg",
        "aac", "ac3", "eac3", "dca", "truehd", "mlp", "flac", "opus", "vorbis", "mp3", "mp2",
        "pcm_s16le", "pcm_s24le", "pcm_f32le", "alac",
        "ass", "ssa", "subrip", "webvtt", "mov_text", "dvbsub", "dvdsub", "pgssub", "cc_dec",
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
        "aformat", "null", "zscale", "tonemap", "yadif", "bwdif", "hwdownload", "hwupload",
        "transpose", "overlay", "select",
    ),
    "bsfs": (
        "h264_mp4toannexb", "hevc_mp4toannexb", "aac_adtstoasc", "extract_extradata", "null",
        "vp9_superframe", "dca_core",
    ),
}

PLATFORM_REQUIRED = {
    "Windows": {"decoders": ("libdav1d", "libzvbi_teletextdec"), "hardware": ("d3d11va", "dxva2", "cuda")},
    "Darwin": {"decoders": ("libaribb24",), "hardware": ("videotoolbox",)},
    "Linux": {"decoders": ("libdav1d", "libzvbi_teletextdec"), "hardware": ()},
}

FLAGS = {
    "decoders": "-decoders",
    "demuxers": "-demuxers",
    "protocols": "-protocols",
    "filters": "-filters",
    "bsfs": "-bsfs",
    "hardware": "-hwaccels",
}

NAME = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.-]*$")


def required(platform):
    merged = {kind: tuple(names) for kind, names in REQUIRED.items()}
    for kind, names in PLATFORM_REQUIRED.get(platform, {}).items():
        merged[kind] = tuple(dict.fromkeys(merged.get(kind, ()) + tuple(names)))
    return merged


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


def listing(ffmpeg, kind, env=None):
    output = subprocess.run([str(ffmpeg), "-hide_banner", "-nostdin", FLAGS[kind]],
                            capture_output=True, text=True, check=True, env=env)
    return names(output.stdout + output.stderr)


def report(label, expected, found):
    missing = sorted(name for name in expected if name not in found)
    print(f"{label}: {len(expected)} required, {len(found)} enabled, {len(missing)} missing")
    for name in missing:
        print(f"  MISSING {name}")
    return missing


def check(ffmpeg, platform, env=None):
    failures, components = [], {}
    for kind, expected in required(platform).items():
        found = listing(ffmpeg, kind, env)
        components[kind] = found
        failures += report(kind, expected, found)
    return failures, components


def main(platform, description):
    import argparse
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument("--ffmpeg", type=Path, required=True)
    args = parser.parse_args()
    if not args.ffmpeg.is_file():
        raise SystemExit(f"Built ffmpeg not found: {args.ffmpeg}")
    failures, components = check(args.ffmpeg, platform)
    print(", ".join(f"{len(found)} {kind}" for kind, found in components.items()))
    if failures:
        print(f"FAIL: {len(failures)} required components are missing")
        return 1
    print("PASS: every required decoder, demuxer, protocol, filter, bitstream filter and hardware decoder is in the runtime")
    return 0


if __name__ == "__main__":
    sys.exit(main("Linux", __doc__))
