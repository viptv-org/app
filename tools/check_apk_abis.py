#!/usr/bin/env python3
"""Verify an APK packages exactly the given ABIs, each with its engine and audio decoder.

Usage: check_apk_abis.py <apk> <comma-separated ABIs>
"""
import sys
import zipfile

REQUIRED = ["libviptv_core.so", "libffmpegJNI.so"]
SHIPPED_ABIS = ["armeabi-v7a", "arm64-v8a", "x86_64"]


def packaged_abis(apk):
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
    return names, sorted({name.split("/")[1] for name in names if name.startswith("lib/") and name.count("/") >= 2})


def verify(apk, expected):
    expected = sorted(expected)
    names, packaged = packaged_abis(apk)
    if packaged != expected:
        raise ValueError(f"APK packages ABIs {packaged or 'none'}, expected {expected}")
    for abi in expected:
        for library in REQUIRED:
            if f"lib/{abi}/{library}" not in names:
                raise ValueError(f"lib/{abi}/{library} is missing")


def main(argv):
    if len(argv) != 2:
        raise SystemExit(__doc__)
    expected = sorted({abi.strip() for abi in argv[1].split(",") if abi.strip()})
    if not expected:
        raise SystemExit("No ABIs given\n" + __doc__)
    try:
        verify(argv[0], expected)
    except ValueError as error:
        raise SystemExit(f"FAIL: {error}")
    print(f"PASS: APK packages only {', '.join(expected)}, each with {', '.join(REQUIRED)}")


if __name__ == "__main__":
    main(sys.argv[1:])
