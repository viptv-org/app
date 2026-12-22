#!/usr/bin/env python3
"""Fail when the shipped Android baseline profile is broken or misses key journeys; warn when it is stale."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys

PROFILE_DIR = "androidApp/src/release/generated/baselineProfiles"
SOURCE_FILE = "androidApp/src/release/generated/baselineProfileSource.txt"
REQUIRED_PACKAGES = (
    "org/viptv/app/player/",
    "org/viptv/app/features/details/",
    "org/viptv/app/features/player/",
    "org/viptv/app/features/search/",
    "org/viptv/app/features/live/",
    "androidx/media3/exoplayer/",
)
DEFAULT_MAX_COMMITS = 1000
RULE = re.compile(r"^(H?S?P?)L([^;]*);(?:->)?(.*)$")
SOURCE_SHA = re.compile(r"^[0-9a-f]{40}$")


def profile_lines(path):
    return [line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def parse_rule(line):
    match = RULE.match(line)
    if not match:
        return None
    flags, class_descriptor, method_descriptor = match.groups()
    return flags, class_descriptor, method_descriptor


def missing_packages(lines, packages=REQUIRED_PACKAGES):
    return [package for package in packages if not any(f"L{package}" in line for line in lines)]


def commits_since(root, source, paths=("composeApp/src",)):
    result = subprocess.run(
        ["git", "rev-list", "--count", f"{source}..HEAD", "--", *paths],
        cwd=root, capture_output=True, text=True,
    )
    if result.returncode != 0:
        raise ValueError(result.stderr.strip() or "git rev-list failed")
    return int(result.stdout.strip())


def check(root, max_commits=DEFAULT_MAX_COMMITS):
    root = Path(root)
    baseline_path = root / PROFILE_DIR / "baseline-prof.txt"
    startup_path = root / PROFILE_DIR / "startup-prof.txt"
    source_path = root / SOURCE_FILE
    errors = []
    for path in (baseline_path, startup_path, source_path):
        if not path.is_file():
            errors.append(f"missing {path.relative_to(root)}")
    if errors:
        return errors, [], {}
    baseline = profile_lines(baseline_path)
    startup = profile_lines(startup_path)
    if not baseline:
        errors.append("baseline-prof.txt is empty")
    missing = missing_packages(baseline)
    if missing:
        errors.append("baseline profile has no rules for: " + ", ".join(missing))
    unparsed = [line for line in baseline + startup if parse_rule(line) is None]
    if unparsed:
        errors.append(f"{len(unparsed)} profile lines do not parse, first: {unparsed[0]}")
    if not startup:
        errors.append("startup-prof.txt is empty")
    if not any("org/viptv/" in line for line in startup):
        errors.append("startup-prof.txt has no org/viptv/ rules")
    source = source_path.read_text(encoding="utf-8").strip().splitlines()
    commit = source[0].strip() if source else ""
    if not SOURCE_SHA.match(commit):
        errors.append(f"{SOURCE_FILE} does not contain a commit SHA")
        return errors, [], {"baseline_rules": len(baseline), "startup_rules": len(startup)}
    ancestor = subprocess.run(["git", "merge-base", "--is-ancestor", commit, "HEAD"], cwd=root)
    if ancestor.returncode != 0:
        errors.append(f"profile source commit {commit} is not an ancestor of HEAD")
        return errors, [], {"baseline_rules": len(baseline), "startup_rules": len(startup), "source_commit": commit}
    count = commits_since(root, commit)
    warnings = []
    if count > max_commits:
        warnings.append(f"baseline profile is stale: {count} commits touched composeApp/src since {commit} (limit {max_commits})")
    return errors, warnings, {
        "baseline_rules": len(baseline),
        "startup_rules": len(startup),
        "source_commit": commit,
        "commits_since": count,
    }


def warn(message):
    print(f"::warning::{message}")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
            stream.write(f"**Warning:** {message}\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--max-commits", type=int, default=DEFAULT_MAX_COMMITS)
    parser.add_argument("--coverage-only", type=Path, metavar="PROFILE")
    args = parser.parse_args()
    if args.coverage_only:
        missing = missing_packages(profile_lines(args.coverage_only))
        if missing:
            raise SystemExit(f"FAIL: {args.coverage_only} has no rules for: {', '.join(missing)}")
        print(f"PASS: {args.coverage_only} covers required journeys")
        return
    errors, warnings, stats = check(args.root, args.max_commits)
    for warning in warnings:
        warn(warning)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
    summary = ", ".join(f"{key}={value}" for key, value in stats.items())
    print(f"PASS: baseline profile covers required journeys ({summary})")


if __name__ == "__main__":
    main()
