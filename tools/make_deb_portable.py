#!/usr/bin/env python3
"""Make a jpackage .deb install on every supported distribution.

jpackage names the packages of the build host, such as libasound2t64, and does not see the
libraries inside JARs. Its install script also fails without the menu directories, which only a
desktop environment creates. Package with a portable JDK such as Temurin: a distribution's own JDK
links that distribution's libraries and is refused.
"""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile

from audit_linux_runtime import audit
from package_linux import package_dependencies


MENU_DIRECTORIES = ("usr", "usr/share", "usr/share/applications", "usr/share/desktop-directories")


def rewrite(package: Path) -> str:
    with tempfile.TemporaryDirectory(prefix=".deb-", dir=package.parent) as temporary:
        tree = Path(temporary) / "tree"
        subprocess.run(["dpkg-deb", "-R", str(package), str(tree)], check=True)
        dependencies = package_dependencies(audit(tree / "opt")["external_sonames"])
        control = tree / "DEBIAN/control"
        text, count = re.subn(r"^Depends:.*$", f"Depends: {dependencies}, xdg-utils", control.read_text(), flags=re.M)
        if count != 1:
            raise SystemExit(f"{package.name}: expected one Depends field")
        control.write_text(text)
        for directory in MENU_DIRECTORIES:
            (tree / directory).mkdir(mode=0o755, exist_ok=True)
        output = Path(temporary) / package.name
        subprocess.run(["dpkg-deb", "--root-owner-group", "-b", str(tree), str(output)], check=True)
        output.replace(package)
    return dependencies


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Directory holding the packaged .deb")
    packages = list(parser.parse_args().directory.glob("*.deb"))
    if len(packages) != 1:
        raise SystemExit(f"Expected one .deb, found {len(packages)}")
    print(f"{packages[0].name}: Depends: {rewrite(packages[0])}")


if __name__ == "__main__":
    main()
