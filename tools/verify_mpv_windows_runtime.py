"""Verify the packaged Windows x64 mpv runtime: bytes, size budget and no code the player never runs."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))

import mpv_runtime_components

PLATFORM = "win32-x86-64"
LIBRARY = "libmpv-2.dll"
SIZE_BUDGET = 90 * (1 << 20)
DLL_BUDGET = 64

FORBIDDEN = (
    "x264", "x265", "svtav1", "aom", "rav1e", "xvid", "theoraenc", "vorbisenc", "whisper", "ggml",
    "caca", "sixel", "cdio", "dvdread", "dvdnav", "dvdcss", "bluray", "rsvg", "cairo", "pango", "glib",
    "gio", "gexiv2", "gtk", "shaderc", "spirv-cross", "vulkan-1", "curl", "gnutls", "libssl", "libcrypto",
    "lua", "mujs", "openal", "libva", "libvpl", "archive", "jxl", "webp", "tiff", "jpeg", "fontconfig",
    "graphite2", "fftw", "harfbuzz-subset", "rubberband", "samplerate", "aribb24", "cdda",
    "libass-9-x", "libmodplug", "gme", "openjp2", "srt", "ssh", "psl", "nghttp", "ngtcp", "idn2",
    "unistring", "tasn1", "hogweed", "nettle", "p11-kit", "gmp", "brotli", "hwy", "thai", "datrie",
    "pixman", "gdk_pixbuf", "protobuf", "abseil", "nspr", "nss",
)

REQUIRED_DLLS = (
    ("avcodec", r"^avcodec-\d+\.dll$"),
    ("avformat", r"^avformat-\d+\.dll$"),
    ("avutil", r"^avutil-\d+\.dll$"),
    ("avfilter", r"^avfilter-\d+\.dll$"),
    ("swscale", r"^swscale-\d+\.dll$"),
    ("swresample", r"^swresample-\d+\.dll$"),
    ("libmpv", r"^libmpv-2\.dll$"),
    ("libass", r"^libass-\d+\.dll$"),
    ("libplacebo", r"^libplacebo-\d+\.dll$"),
    ("libzimg", r"^libzimg-\d+\.dll$"),
    ("libdav1d", r"^libdav1d(-\d+)?\.dll$"),
    ("libdovi", r"^libdovi\.dll$"),
    ("harfbuzz", r"^libharfbuzz-\d+\.dll$"),
    ("freetype", r"^libfreetype-\d+\.dll$"),
    ("fribidi", r"^libfribidi-\d+\.dll$"),
    ("libunibreak", r"^libunibreak-\d+\.dll$"),
    ("uchardet", r"^libuchardet\.dll$"),
    ("libiconv", r"^libiconv-\d+\.dll$"),
    ("libxml2", r"^libxml2-\d+\.dll$"),
    ("libzvbi", r"^libzvbi-\d+\.dll$"),
    ("libpng", r"^libpng\d*-\d+\.dll$"),
    ("libintl", r"^libintl-\d+\.dll$"),
    ("zlib", r"^zlib\d+\.dll$"),
    ("libwinpthread", r"^libwinpthread-\d+\.dll$"),
    ("libgcc", r"^libgcc_s_seh-\d+\.dll$"),
    ("libstdc++", r"^libstdc\+\+-\d+\.dll$"),
)


def sha(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def shipped_dlls(manifest):
    return sorted(name for name in manifest.get("files", {}) if name.lower().endswith(".dll"))


def manifest_problems(manifest, sizes=None):
    problems = []
    shipped = shipped_dlls(manifest)
    for name in shipped:
        lowered = name.lower()
        for word in FORBIDDEN:
            if word in lowered:
                problems.append(f"{name} is code the player never runs ({word})")
    for label, pattern in REQUIRED_DLLS:
        if not any(re.match(pattern, name, re.IGNORECASE) for name in shipped):
            problems.append(f"required DLL for {label} is missing")
    if sizes is not None:
        total = sum(sizes.get(name, 0) for name in manifest.get("files", {}))
        if total > SIZE_BUDGET:
            problems.append(f"runtime is {total / (1 << 20):.1f} MiB, over the {SIZE_BUDGET / (1 << 20):.0f} MiB budget")
    if len(shipped) > DLL_BUDGET:
        problems.append(f"runtime ships {len(shipped)} DLLs, over the {DLL_BUDGET} budget")
    for component in manifest.get("components", []):
        if not component.get("license_files"):
            problems.append(f"component {component.get('name')!r} ships no licence text")
    owned = {name for component in manifest.get("components", []) for name in component.get("files", [])}
    for name in shipped:
        if name not in owned:
            problems.append(f"{name} belongs to no component")
    return problems


def inspect(runtime, tools=None):
    runtime = Path(runtime)
    manifest = json.loads((runtime / "manifest.json").read_text())
    problems = []
    if manifest.get("platform") != PLATFORM:
        problems.append(f"manifest platform is {manifest.get('platform')!r}, expected {PLATFORM!r}")
    if manifest.get("abi_major") != 2:
        problems.append(f"manifest abi_major is {manifest.get('abi_major')!r}, expected 2")
    if manifest.get("library") != LIBRARY or LIBRARY not in manifest.get("files", {}):
        problems.append(f"manifest library is not the bundled {LIBRARY}")
    for name, digest in manifest.get("files", {}).items():
        if Path(name).name != name:
            problems.append(f"manifest file {name!r} is not a flat name")
            continue
        path = runtime / name
        if not path.is_file():
            problems.append(f"manifest file {name} is missing")
        elif sha(path) != digest:
            problems.append(f"manifest checksum mismatch for {name}")
    shipped = shipped_dlls(manifest)
    extra = sorted(path.name for path in runtime.glob("*.dll") if path.name not in manifest.get("files", {}))
    if extra:
        problems.append(f"runtime holds unchecksummed DLLs: {extra}")
    sizes = {name: (runtime / name).stat().st_size for name in manifest.get("files", {}) if (runtime / name).is_file()}
    problems += manifest_problems(manifest, sizes)
    total = sum(sizes.values())
    components = manifest.get("components") or []
    if not components:
        problems.append("manifest has no component licence metadata")
    for component in components:
        if not component.get("version") or not component.get("licence"):
            problems.append(f"component {component.get('name')!r} lacks a version or licence")
        for name in component.get("license_files", []):
            if not (runtime / name).is_file():
                problems.append(f"component {component.get('name')} licence text {name} is missing")
    listed = None
    if tools is not None:
        ffmpeg = Path(tools) / "ffmpeg.exe"
        if not ffmpeg.is_file():
            problems.append(f"{ffmpeg} is missing, so the shipped decoders cannot be listed")
        else:
            environment = dict(os.environ)
            environment["PATH"] = str(Path(runtime).resolve()) + os.pathsep + environment.get("PATH", "")
            failures, listed = mpv_runtime_components.check(ffmpeg, "Windows", environment)
            problems += [f"Ffmpeg lost {name}" for name in failures]
            print(f"runtime lists {len(listed['decoders'])} decoders, {len(listed['demuxers'])} demuxers, "
                  f"{len(listed['protocols'])} protocols, {len(listed['filters'])} filters, "
                  f"{len(listed['bsfs'])} bitstream filters, hardware {', '.join(sorted(listed['hardware']))}")
    return {"manifest": manifest, "dlls": shipped, "sizes": sizes, "total": total, "problems": problems,
            "components": {kind: sorted(names) for kind, names in listed.items()} if listed else {}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--tools", type=Path, help="Directory holding the built ffmpeg.exe")
    parser.add_argument("--json-out", type=Path)
    args = parser.parse_args()
    result = inspect(args.runtime, args.tools)
    manifest = result["manifest"]
    for name in result["dlls"]:
        print(f"  {result['sizes'].get(name, 0):>10} B  {name}")
    for component in manifest.get("components", []):
        print(f"  {component.get('label')} {component.get('version')} ({component.get('licence')})")
    for problem in result["problems"]:
        print(f"FAIL {problem}")
    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps({
            "platform": manifest.get("platform"),
            "dll_count": len(result["dlls"]),
            "file_count": len(manifest.get("files", {})),
            "unpacked_bytes": result["total"],
            "components": manifest.get("components", []),
            "ffmpeg_components": result["components"],
            "system_libraries": manifest.get("system_libraries", []),
            "problems": result["problems"],
        }, indent=2) + "\n")
    if result["problems"]:
        raise SystemExit(f"Windows mpv runtime check failed with {len(result['problems'])} problem(s)")
    print(f"Windows mpv runtime verified: {len(result['dlls'])} DLLs, "
          f"{len(manifest.get('files', {}))} files, {result['total'] / (1 << 20):.1f} MiB, "
          f"every component has a licence text")


if __name__ == "__main__":
    main()
