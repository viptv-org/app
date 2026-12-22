#!/usr/bin/env python3
"""Linux x86-64 desktop runtime policy: glibc floors, host libraries and baseline ISA.

Libraries that choose their SIMD from CPUID at runtime legitimately contain v3 instructions, so the
instruction scan skips them; tools/verify_linux_mpv_containers.py plays them on a baseline CPU instead.
Bundled libraries carry private names, or GTK and drivers in the same process would resolve to them.
"""
from pathlib import Path
import hashlib
import json
import re
import tempfile
import zipfile

from audit_linux_runtime import audit, elf_requirements, v3_instruction_samples

MPV_PLATFORM = "linux-x86-64"
MPV_RUNTIME_PREFIX = "mpv-runtime/linux-x86-64/"
MPV_GLIBC_FLOOR = (2, 31)
IMAGE_FLOORS = {"GLIBC": (2, 34), "GLIBCXX": (3, 4, 22), "CXXABI": (1, 3, 9), "GCC": (4, 2, 0)}
BASELINE_VARIANTS = {"amd64", "x86-64", "x86-64-baseline", "baseline"}
PRIVATE_PREFIX = "libviptv-"
RUNTIME_DISPATCHED_LIBRARIES = {
    PRIVATE_PREFIX + name
    for name in ("avcodec", "avfilter", "avutil", "swresample", "swscale", "ass", "dav1d", "zimg")
}
HOST_MPV_LIBRARIES = {
    "ld-linux-x86-64.so.2", "libc.so.6", "libm.so.6", "libpthread.so.0", "libdl.so.2", "librt.so.1",
    "libresolv.so.2", "libstdc++.so.6", "libgcc_s.so.1", "libgnutls.so.30",
}
FORBIDDEN_MPV_LIBRARIES = HOST_MPV_LIBRARIES | {
    "libmvec.so.1", "libutil.so.1", "libanl.so.1", "libdbus-1.so.3", "libsystemd.so.0",
    "libpulse.so.0", "libpipewire-0.3.so.0", "libasound.so.2", "libjack.so.0", "libsndio.so.7", "libsdl2-2.0.so.0", "libudev.so.1",
    "libGL.so.1", "libEGL.so.1", "libGLX.so.0", "libOpenGL.so.0", "libGLdispatch.so.0",
    "libvulkan.so.1", "libdrm.so.2", "libgbm.so.1", "libwayland-client.so.0",
    "libva.so.2", "libva-drm.so.2", "libva-x11.so.2", "libva-wayland.so.2", "libvdpau.so.1",
    "libX11.so.6", "libXext.so.6", "libXpresent.so.1", "libXrandr.so.2", "libXss.so.1",
}


def version_key(version: str):
    family, separator, number = version.partition("_")
    if not separator or not re.fullmatch(r"\d+(?:\.\d+)*", number):
        return family, None
    return family, tuple(int(part) for part in number.split("."))


def baseline_issues(label: str, entry: dict) -> list:
    issues = []
    if entry["class"] != "ELF64" or "X86-64" not in entry["machine"]:
        issues.append(f"{label}: missing x86-64 baseline (class={entry['class']!r}, machine={entry['machine']!r})")
    for value in entry["isa_needed"] + entry["feature_needed"]:
        if value not in BASELINE_VARIANTS:
            issues.append(f"{label}: ELF note requires {value}, above the x86-64 baseline")
    for value in entry["architecture_variant"]:
        if value not in BASELINE_VARIANTS:
            issues.append(f"{label}: ELF note declares architecture variant {value}, above the x86-64 baseline")
    return issues


def floor_issues(label: str, version_needs: dict, floors: dict) -> list:
    issues = []
    for provider, versions in version_needs.items():
        for version in versions:
            family, key = version_key(version)
            if key is None:
                continue
            floor = floors.get(family)
            if floor is not None and key > floor:
                issues.append(
                    f"{label}: requires {version} from {provider} above the floor "
                    f"{family}_{'.'.join(map(str, floor))}"
                )
    return issues


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def upstream_name(name: str) -> str:
    return "lib" + name[len(PRIVATE_PREFIX):] if name.startswith(PRIVATE_PREFIX) else name


def check_mpv_runtime(runtime: Path, manifest: dict) -> list:
    issues = []
    if manifest.get("platform") != MPV_PLATFORM:
        issues.append(f"mpv runtime platform is {manifest.get('platform')!r}, expected {MPV_PLATFORM}")
    if manifest.get("abi_major") != 2:
        issues.append(f"mpv runtime abi_major is {manifest.get('abi_major')!r}, expected 2")
    library = manifest.get("library")
    files = manifest.get("files") or {}
    if library not in files:
        issues.append(f"mpv runtime library {library!r} is missing from its manifest files")
    for name, digest in sorted(files.items()):
        path = runtime / name
        if Path(name).name != name or name in (".", ".."):
            issues.append(f"mpv runtime file name escapes the runtime directory: {name}")
            continue
        if not path.is_file():
            issues.append(f"mpv runtime file is missing: {name}")
            continue
        if sha256(path) != digest:
            issues.append(f"mpv runtime checksum mismatch: {name}")
        if upstream_name(name) in FORBIDDEN_MPV_LIBRARIES:
            issues.append(f"mpv runtime bundles host library {upstream_name(name)}")
    for path in sorted(runtime.rglob("*")):
        if not path.is_file() or path.name == "manifest.json":
            continue
        with path.open("rb") as stream:
            if stream.read(4) != b"\x7fELF":
                continue
        label = f"mpv-runtime/{path.name}"
        entry = elf_requirements(path)
        if path.name != library and not path.name.startswith(PRIVATE_PREFIX):
            issues.append(f"{label}: keeps a name that host libraries can resolve to")
        for soname in entry["sonames"]:
            if soname != path.name:
                issues.append(f"{label}: declares the soname {soname}")
        issues.extend(baseline_issues(label, entry))
        issues.extend(floor_issues(label, entry["version_needs"], {"GLIBC": MPV_GLIBC_FLOOR}))
        for name in entry["needed"]:
            if name not in files and name not in HOST_MPV_LIBRARIES:
                issues.append(f"{label}: needs {name}, which is neither bundled nor on every host")
        samples = [] if path.name.split(".")[0] in RUNTIME_DISPATCHED_LIBRARIES else v3_instruction_samples(path)
        if samples:
            issues.append(f"{label}: uses x86-64-v3 instructions, for example: {'; '.join(samples)}")
    return issues


def check_linux_image(image: Path) -> list:
    result = audit(image)
    issues = []
    for family, requirement in result["minimum_symbol_versions"].items():
        floor = IMAGE_FLOORS.get(family)
        key = tuple(map(int, requirement["version"].split("_", 1)[1].split(".")))
        if floor is None or key > floor:
            issues.append(
                f"{requirement['required_by']}: requires {requirement['version']} above the packaged ELF floor"
            )
    for entry in result["elf_files"]:
        issues.extend(baseline_issues(entry["file"], entry))
    with tempfile.TemporaryDirectory(prefix="viptv-linux-mpv-check-") as temporary:
        for jar in sorted(image.rglob("*.jar")):
            with zipfile.ZipFile(jar) as archive:
                if MPV_RUNTIME_PREFIX + "manifest.json" not in archive.namelist():
                    continue
                manifest = json.loads(archive.read(MPV_RUNTIME_PREFIX + "manifest.json"))
                runtime = Path(temporary) / jar.name
                runtime.mkdir()
                for name in manifest.get("files", {}):
                    if Path(name).name == name:
                        (runtime / name).write_bytes(archive.read(MPV_RUNTIME_PREFIX + name))
                issues.extend(
                    f"{jar.relative_to(image)}!{issue}" for issue in check_mpv_runtime(runtime, manifest)
                )
    return issues
