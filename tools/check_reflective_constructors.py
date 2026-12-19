#!/usr/bin/env python3
"""Verify R8 kept the no-argument constructor of every component the merged manifest
declares for reflective creation: Firebase/ML Kit component registrars, datatransport
backends and androidx.startup initializers.

Usage: check_reflective_constructors.py <merged AndroidManifest.xml> <R8 seeds.txt>
"""
import sys
import xml.etree.ElementTree as ElementTree

ANDROID_NAME = "{http://schemas.android.com/apk/res/android}name"
ANDROID_VALUE = "{http://schemas.android.com/apk/res/android}value"
PREFIXES = ("com.google.firebase.components:", "backend:")


def reflective_classes(manifest_path):
    classes = set()
    for element in ElementTree.parse(manifest_path).iter("meta-data"):
        name = element.get(ANDROID_NAME, "")
        value = element.get(ANDROID_VALUE, "")
        for prefix in PREFIXES:
            if name.startswith(prefix):
                classes.add(name[len(prefix):])
        if value == "androidx.startup":
            classes.add(name)
    return sorted(classes)


def kept_no_arg_constructors(seeds_path):
    kept = set()
    with open(seeds_path, encoding="utf-8") as seeds:
        for line in seeds:
            owner, separator, member = line.strip().partition(": ")
            if separator and member == owner.rsplit(".", 1)[-1].rsplit("$", 1)[-1] + "()":
                kept.add(owner)
    return kept


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    classes = reflective_classes(sys.argv[1])
    if not classes:
        raise SystemExit(f"FAIL: {sys.argv[1]} declares no reflectively created components")
    missing = [name for name in classes if name not in kept_no_arg_constructors(sys.argv[2])]
    if missing:
        raise SystemExit(
            "FAIL: R8 can strip the no-argument constructor of:\n  "
            + "\n  ".join(missing)
            + "\nAdd a keep rule for it to androidApp/proguard-rules.pro"
        )
    print(f"PASS: {len(classes)} reflectively created components keep their no-argument constructor")


if __name__ == "__main__":
    main()
