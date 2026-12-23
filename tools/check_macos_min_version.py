"""Check every Mach-O in the macOS app bundle against the declared deployment floor."""
from pathlib import Path
import argparse
import plistlib
import struct
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
FLOOR_FILE = ROOT / "tools/macos-deployment-target.txt"
DEFAULT_IMAGE = ROOT / "composeApp/build/compose/binaries/main/app"

MH_MAGIC = 0xfeedface
MH_MAGIC_64 = 0xfeedfacf
FAT_MAGIC = 0xcafebabe
FAT_MAGIC_64 = 0xcafebabf
CPU_ARM64 = 0x0100000c
CPU_X86_64 = 0x01000007
CPU_ARM = 0x0000000c
CPU_I386 = 0x00000007
LC_VERSION_MIN_MACOSX = 0x24
LC_BUILD_VERSION = 0x32
PLATFORM_MACOS = 1
ARCH_NAMES = {CPU_ARM64: "arm64", CPU_X86_64: "x86_64", CPU_ARM: "arm", CPU_I386: "i386", 0x01000012: "arm64_32"}


def floor():
    return FLOOR_FILE.read_text().strip()


def version_tuple(text):
    parts = [int(part) for part in text.split(".") if part]
    while len(parts) < 3:
        parts.append(0)
    return tuple(parts[:3])


def version_text(encoded):
    major, minor, patch = (encoded >> 16) & 0xffff, (encoded >> 8) & 0xff, encoded & 0xff
    return f"{major}.{minor}.{patch}" if patch else f"{major}.{minor}"


def looks_macho(head):
    if len(head) < 8:
        return False
    for endian in ("<", ">"):
        magic = struct.unpack_from(endian + "I", head, 0)[0]
        if magic in (MH_MAGIC, MH_MAGIC_64):
            return True
        if magic in (FAT_MAGIC, FAT_MAGIC_64):
            count = struct.unpack_from(endian + "I", head, 4)[0]
            if 1 <= count <= 32 and len(head) >= 12:
                return struct.unpack_from(endian + "I", head, 8)[0] in ARCH_NAMES
    return False


def thin_slice(data, offset, size):
    if len(data) < offset + 28:
        return None
    little = struct.unpack_from("<I", data, offset)[0]
    big = struct.unpack_from(">I", data, offset)[0]
    if little == MH_MAGIC_64:
        endian, header = "<", 32
    elif little == MH_MAGIC:
        endian, header = "<", 28
    elif big == MH_MAGIC_64:
        endian, header = ">", 32
    elif big == MH_MAGIC:
        endian, header = ">", 28
    else:
        return None
    if len(data) < offset + header:
        return None
    magic, cputype, cpusubtype, filetype, ncmds, sizeofcmds, flags = struct.unpack_from(endian + "7I", data, offset)
    position = offset + header
    limit = min(offset + size, offset + header + sizeofcmds, len(data))
    entry = {"arch": ARCH_NAMES.get(cputype, f"cpu-{cputype:#x}"), "platform": PLATFORM_MACOS, "encoded": None}
    for _ in range(ncmds):
        if position + 8 > limit:
            break
        command, command_size = struct.unpack_from(endian + "II", data, position)
        if command_size < 8 or position + command_size > limit:
            break
        if command == LC_BUILD_VERSION and command_size >= 24:
            platform, minos, sdk, ntools = struct.unpack_from(endian + "4I", data, position + 8)
            entry["platform"] = platform
            entry["encoded"] = minos
            break
        if command == LC_VERSION_MIN_MACOSX and command_size >= 16:
            encoded, sdk = struct.unpack_from(endian + "2I", data, position + 8)
            entry["encoded"] = encoded
            break
        position += command_size
    return entry


def parse_macho(data):
    for endian in ("<", ">"):
        magic = struct.unpack_from(endian + "I", data, 0)[0]
        if magic in (MH_MAGIC, MH_MAGIC_64):
            entry = thin_slice(data, 0, len(data))
            return [entry] if entry else []
        if magic in (FAT_MAGIC, FAT_MAGIC_64):
            count = struct.unpack_from(endian + "I", data, 4)[0]
            if not 1 <= count <= 32:
                continue
            fat64 = magic == FAT_MAGIC_64
            entry_format = endian + ("iiQQII" if fat64 else "iiIII")
            entries = struct.Struct(entry_format)
            position = 8
            slices = []
            for _ in range(count):
                if position + entries.size > len(data):
                    break
                cputype, cpusubtype, offset, size, align = entries.unpack_from(data, position)[:5]
                position += entries.size
                entry = thin_slice(data, offset, size)
                if entry:
                    slices.append(entry)
            if slices:
                return slices
    return []


def packaged_machos(app):
    for path in sorted(app.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(app).as_posix()
        with path.open("rb") as stream:
            head = stream.read(512)
        if looks_macho(head):
            yield relative, path.read_bytes()
            continue
        if not zipfile.is_zipfile(path):
            continue
        with zipfile.ZipFile(path) as archive:
            for info in sorted(archive.infolist(), key=lambda entry: entry.filename):
                if info.is_dir():
                    continue
                with archive.open(info) as stream:
                    head = stream.read(512)
                if not looks_macho(head):
                    continue
                yield f"{relative}!{info.filename}", archive.read(info)


def declared_minimum(app):
    plist = app / "Contents/Info.plist"
    if not plist.is_file():
        return None
    return plistlib.loads(plist.read_bytes()).get("LSMinimumSystemVersion")


def inspect(app):
    target = floor()
    target_version = version_tuple(target)
    declared = declared_minimum(app)
    rows, failures = [], []
    if declared is None or version_tuple(declared) != target_version:
        failures.append(f"LSMinimumSystemVersion is {declared!r}, expected {target!r}")
    for name, data in packaged_machos(app):
        slices = parse_macho(data)
        if not slices:
            failures.append(f"{name}: unreadable Mach-O header")
            continue
        if not any(entry["arch"] == "arm64" for entry in slices) and not ("darwin-x86-64/" in name and all(entry["arch"] == "x86_64" for entry in slices)):
            failures.append(f"{name}: no arm64 slice ({', '.join(entry['arch'] for entry in slices)})")
        for entry in slices:
            if entry["platform"] != PLATFORM_MACOS:
                failures.append(f"{name} ({entry['arch']}): platform {entry['platform']} is not macOS")
                continue
            if entry["encoded"] is None:
                failures.append(f"{name} ({entry['arch']}): no LC_BUILD_VERSION or LC_VERSION_MIN_MACOSX")
                continue
            minos = version_text(entry["encoded"])
            rows.append((entry["encoded"], minos, entry["arch"], name))
            if version_tuple(minos) > target_version:
                failures.append(f"{name} ({entry['arch']}): minos {minos} > {target}")
    rows.sort(key=lambda row: (-row[0], row[3], row[2]))
    print(f"macOS deployment floor: {target}")
    print(f"Info.plist LSMinimumSystemVersion: {declared}")
    print(f"Mach-O slices: {len(rows)} in {len({row[3] for row in rows})} files")
    print(f"{'minos':<8} {'arch':<8} path")
    for _, minos, arch, name in rows:
        print(f"{minos:<8} {arch:<8} {name}")
    if rows:
        worst = rows[0]
        print(f"Newest minos: {worst[1]} ({worst[3]} {worst[2]})")
    if failures:
        print(f"FAIL: {len(failures)} minimum version problems")
        for failure in failures:
            print(f"  {failure}")
        return 1
    print(f"PASS: every Mach-O targets macOS {target} or older")
    return 0


def resolve_bundle(image):
    if image.suffix == ".app":
        return image
    bundles = sorted(path for path in image.glob("*.app") if path.is_dir())
    if len(bundles) != 1:
        raise SystemExit(f"Expected one app bundle in {image}, found {len(bundles)}")
    return bundles[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", nargs="?", type=Path, default=DEFAULT_IMAGE)
    args = parser.parse_args()
    if not args.image.is_dir():
        raise SystemExit(f"Packaging output not found: {args.image}")
    return inspect(resolve_bundle(args.image))


if __name__ == "__main__":
    sys.exit(main())
