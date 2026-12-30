#!/usr/bin/env python3
"""Inventory Linux x86_64 ELF dependencies, including native resources in JARs.

Static symbol floors are necessary conditions, not a distribution-install test.
Does not resolve optional dlopen drivers/plugins or test hardware acceleration.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


V3_BMI_MNEMONICS = {
    "andn", "bextr", "blsi", "blsmsk", "blsr", "bzhi", "mulx", "pdep", "pext",
    "rorx", "sarx", "shlx", "shrx", "movbe",
}
INSTRUCTION_PREFIXES = {
    "lock", "rep", "repe", "repz", "repne", "repnz", "data16", "data32",
    "cs", "ds", "es", "fs", "gs", "ss", "addr32", "addr16", "bnd", "notrack",
    "xacquire", "xrelease",
}
OPMASK_MNEMONIC = re.compile(r"^k(and|andn|andnr|mov|not|or|ortest|shiftl|shiftr|unpckbw|xor|xnor|add|test)")


def elf_requirements(path: Path) -> dict:
    dynamic = subprocess.check_output(["readelf", "-d", str(path)], text=True)
    needed = re.findall(r"\(NEEDED\).*?\[(.+?)\]", dynamic)
    sonames = re.findall(r"\(SONAME\).*?\[(.+?)\]", dynamic)
    header = subprocess.check_output(["readelf", "-h", str(path)], text=True)
    elf_class = re.search(r"^\s*Class:\s+(.+?)\s*$", header, re.M)
    machine = re.search(r"^\s*Machine:\s+(.+?)\s*$", header, re.M)
    # Binutils 2.42 prints every note but exits 1 on an unknown type such as .note.dlopen.
    notes = subprocess.run(["readelf", "-n", str(path)], text=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout
    isa_needed = [item.strip() for raw in re.findall(r"x86 ISA needed:\s*(.+)", notes) for item in raw.split(",")]
    feature_needed = [item.strip() for raw in re.findall(r"x86 feature needed:\s*(.+)", notes) for item in raw.split(",")]
    architecture_variant = re.findall(r'architectureVariant["\']?\s*[:=]\s*["\']?([A-Za-z0-9_-]+)', notes)
    versions = subprocess.check_output(["readelf", "--version-info", str(path)], text=True)
    requirements = {}
    provider = None
    in_needs = False
    for line in versions.splitlines():
        if line.startswith("Version needs section"):
            in_needs = True
        elif line.startswith("Version ") and "section" in line:
            in_needs = False
        if not in_needs:
            continue
        match = re.search(r"File: (\S+)", line)
        if match:
            provider = match[1]
        match = re.search(r"Name: ((?:GLIBCXX|GLIBC|CXXABI|GCC)_[\w.]+)", line)
        if match:
            requirements.setdefault(provider, []).append(match[1])
    return {
        "needed": needed,
        "sonames": sonames,
        "class": elf_class.group(1) if elf_class else "",
        "machine": machine.group(1) if machine else "",
        "isa_needed": [item for item in isa_needed if item],
        "feature_needed": [item for item in feature_needed if item],
        "architecture_variant": architecture_variant,
        "version_needs": requirements,
    }


def v3_instruction_samples(path: Path, limit: int = 5) -> list:
    output = subprocess.check_output(
        ["objdump", "-d", "--no-show-raw-insn", str(path)], text=True, errors="replace"
    )
    samples = []
    for line in output.splitlines():
        match = re.match(r"^\s*[0-9a-f]+:\s+(.*)$", line)
        if not match:
            continue
        tokens = match.group(1).split()
        index = 0
        while index < len(tokens) and tokens[index] in INSTRUCTION_PREFIXES:
            index += 1
        if index >= len(tokens):
            continue
        mnemonic = tokens[index].lower()
        if (mnemonic.startswith("v") and mnemonic not in ("verr", "verw")) or \
                mnemonic in V3_BMI_MNEMONICS or OPMASK_MNEMONIC.match(mnemonic):
            samples.append(line.strip())
            if len(samples) >= limit:
                break
    return samples


def audit(image: Path) -> dict:
    image = image.resolve()
    entries = []
    provided = set()
    with tempfile.TemporaryDirectory(prefix="viptv-elf-audit-") as temporary:
        files = []
        for path in image.rglob("*"):
            if path.is_file():
                with path.open("rb") as stream:
                    if stream.read(4) == b"\x7fELF":
                        files.append((str(path.relative_to(image)), path))
        for jar in image.rglob("*.jar"):
            with zipfile.ZipFile(jar) as archive:
                for name in archive.namelist():
                    if name == "libskiko-linux-x64.so" or (
                        ".so" in Path(name).name and any(part in name for part in ("linux-x64/", "linux-x86-64/"))
                    ):
                        path = Path(temporary) / str(len(files))
                        path.write_bytes(archive.read(name))
                        files.append((str(jar.relative_to(image)) + "!" + name, path))
        for label, path in files:
            requirements = elf_requirements(path)
            provided.update(requirements["sonames"] or [Path(label.split("!")[-1]).name])
            entries.append({
                "file": label,
                "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                "needed": requirements["needed"],
                "version_needs": requirements["version_needs"],
                "class": requirements["class"],
                "machine": requirements["machine"],
                "isa_needed": requirements["isa_needed"],
                "feature_needed": requirements["feature_needed"],
                "architecture_variant": requirements["architecture_variant"],
            })
    maxima = {}
    for entry in entries:
        entry["external_needed"] = [name for name in entry["needed"] if name not in provided]
        for provider, versions in entry["version_needs"].items():
            if provider in provided:
                continue
            for version in versions:
                family, number = version.split("_", 1)
                if not re.fullmatch(r"\d+(?:\.\d+)*", number):
                    continue
                key = tuple(map(int, number.split(".")))
                if family not in maxima or key > maxima[family][0]:
                    maxima[family] = (key, version, entry["file"])
    return {"image": str(image), "elf_count": len(entries),
            "external_sonames": sorted({name for entry in entries for name in entry["external_needed"]}),
            "minimum_symbol_versions": {family: {"version": value[1], "required_by": value[2]}
                                        for family, value in maxima.items()},
            "elf_files": entries,
            "scope": "Static Linux x86_64 ELF requirements; bundled providers excluded from external floors. Optional dlopen drivers/plugins and actual distribution installation are not qualified."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = audit(args.image)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps({key: value for key, value in result.items() if key != "elf_files"}, indent=2))
