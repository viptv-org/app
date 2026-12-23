#!/usr/bin/env python3
"""Verify R8 kept the constructor of every component the merged manifest declares for
reflective creation: the no-argument one of Firebase/ML Kit component registrars,
datatransport backends and androidx.startup initializers, and the (Context) one of
androidx.credentials providers.

Usage: check_reflective_constructors.py <merged AndroidManifest.xml> <R8 seeds.txt>
"""
import sys
import xml.etree.ElementTree as ElementTree

ANDROID_NAME = "{http://schemas.android.com/apk/res/android}name"
ANDROID_VALUE = "{http://schemas.android.com/apk/res/android}value"
PREFIXES = ("com.google.firebase.components:", "backend:")
CREDENTIAL_PROVIDER = "androidx.credentials.CREDENTIAL_PROVIDER_KEY"


def reflective_constructors(manifest_path):
    constructors = set()
    for element in ElementTree.parse(manifest_path).iter("meta-data"):
        name = element.get(ANDROID_NAME, "")
        value = element.get(ANDROID_VALUE, "")
        for prefix in PREFIXES:
            if name.startswith(prefix):
                constructors.add((name[len(prefix):], "()"))
        if value == "androidx.startup":
            constructors.add((name, "()"))
        if name == CREDENTIAL_PROVIDER:
            constructors.add((value, "(android.content.Context)"))
    return sorted(constructors)


def kept_constructors(seeds_path):
    kept = set()
    with open(seeds_path, encoding="utf-8") as seeds:
        for line in seeds:
            owner, separator, member = line.strip().partition(": ")
            constructor = owner.rsplit(".", 1)[-1].rsplit("$", 1)[-1]
            if separator and member.startswith(constructor + "("):
                kept.add((owner, member[len(constructor):]))
    return kept


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    constructors = reflective_constructors(sys.argv[1])
    if not constructors:
        raise SystemExit(f"FAIL: {sys.argv[1]} declares no reflectively created components")
    kept = kept_constructors(sys.argv[2])
    missing = [name + parameters for name, parameters in constructors if (name, parameters) not in kept]
    if missing:
        raise SystemExit(
            "FAIL: R8 can strip the constructor of:\n  "
            + "\n  ".join(missing)
            + "\nAdd a keep rule for it to androidApp/proguard-rules.pro"
        )
    print(f"PASS: {len(constructors)} reflectively created components keep their constructor")


if __name__ == "__main__":
    main()
