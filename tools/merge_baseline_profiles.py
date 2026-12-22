#!/usr/bin/env python3
"""Merge device baseline profiles, keeping every flag a rule has on any device."""
import argparse
from pathlib import Path
import re

RULE = re.compile(r"^(H?S?P?)L([^;]*);(?:->)?(.*)$")


def merge_rule_files(paths):
    flags = {}
    for path in paths:
        for line in path.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line:
                continue
            match = RULE.match(line)
            if not match:
                raise SystemExit(f"{path}: cannot parse rule: {line}")
            rule_flags, class_descriptor, method_descriptor = match.groups()
            rule = line[len(rule_flags):]
            flags.setdefault((class_descriptor, method_descriptor, rule), set()).update(rule_flags)
    return ["".join(flag for flag in "HSP" if flag in found) + key[-1] for key, found in sorted(flags.items(), key=lambda item: item[0])]


def merge(input_dirs, output_dir, source_commit, source_file):
    output_dir = Path(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    for name in ("baseline-prof.txt", "startup-prof.txt"):
        paths = [Path(directory) / name for directory in input_dirs]
        missing = [str(path) for path in paths if not path.is_file()]
        if missing:
            raise SystemExit(f"missing profile input: {', '.join(missing)}")
        rules = merge_rule_files(paths)
        if not rules:
            raise SystemExit(f"no rules merged for {name}")
        (output_dir / name).write_text("\n".join(rules) + "\n", encoding="utf-8")
    Path(source_file).parent.mkdir(parents=True, exist_ok=True)
    Path(source_file).write_text(source_commit.strip() + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", action="append", type=Path, required=True, dest="inputs")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--source", required=True)
    parser.add_argument("--source-file", type=Path, required=True)
    args = parser.parse_args()
    merge(args.inputs, args.output, args.source, args.source_file)


if __name__ == "__main__":
    main()
