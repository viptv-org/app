#!/usr/bin/env python3
"""Verify a portable Linux x86-64 libmpv runtime against the glibc floor and baseline ISA."""
import argparse
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_linux_runtime import elf_requirements, v3_instruction_samples
from linux_desktop_check import MPV_GLIBC_FLOOR, check_mpv_runtime, version_key


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, required=True)
    args = parser.parse_args()
    manifest = json.loads((args.runtime / "manifest.json").read_text())
    issues = check_mpv_runtime(args.runtime, manifest)
    libraries = sorted(path for path in args.runtime.iterdir() if path.is_file() and ".so" in path.name)
    maximum = None
    for path in libraries:
        for versions in elf_requirements(path)["version_needs"].values():
            for version in versions:
                family, key = version_key(version)
                if family == "GLIBC" and key is not None and (maximum is None or key > maximum[0]):
                    maximum = (key, version)
    total = sum(path.stat().st_size for path in args.runtime.iterdir() if path.is_file())
    if issues:
        print("\n".join(issues), file=sys.stderr)
        raise SystemExit(f"Linux mpv runtime check failed with {len(issues)} issue(s)")
    print(f"Linux mpv runtime verified: {len(manifest['files'])} files, {len(libraries)} libraries, "
          f"{total / (1 << 20):.1f} MiB, glibc floor {'.'.join(map(str, MPV_GLIBC_FLOOR))}, "
          f"maximum GLIBC symbol {maximum[1] if maximum else 'none'}, no x86-64-v3 instructions outside CPUID-dispatched libraries")


if __name__ == "__main__":
    main()
