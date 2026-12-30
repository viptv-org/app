#!/usr/bin/env python3
"""Package the native desktop image of this checkout for in-place upgrades."""
import argparse
import os
import platform
import shutil
import subprocess
import tempfile
from pathlib import Path

from audit_linux_runtime import audit
from check_packaged_version import ROOT, commit, native_installer_name, only
from package_linux import build_deb
from publish_desktop_update import pack_image, version_from_cfg


def build_msi(image, output, version):
    wix = Path(os.environ["WIX"]) / "bin"
    source = ROOT / "packaging/windows/main.wxs"
    icon = ROOT / "composeApp/src/desktopMain/resources/viptv-app-icon.ico"
    with tempfile.TemporaryDirectory(dir=output.parent) as temporary:
        subprocess.run([wix / "heat.exe", "dir", image, "-gg", "-srd", "-sreg", "-scom",
                        "-dr", "INSTALLDIR", "-cg", "NativePayload", "-var", "var.NativeImage",
                        "-out", "payload.wxs"], cwd=temporary, check=True)
        subprocess.run([wix / "candle.exe", "-arch", "x64", f"-dVersion={version}", f"-dIcon={icon}",
                        f"-dNativeImage={image}", source, "payload.wxs"], cwd=temporary, check=True)
        subprocess.run([wix / "light.exe", "-out", output, "-spdb", "main.wixobj", "payload.wixobj"],
                       cwd=temporary, check=True)


def package(image, output, inputs):
    count, sha = commit(ROOT)
    version = f"0.1.{count}+{sha}"
    config = only(image.rglob("VIPTV.cfg"), "native build config")
    if version_from_cfg(config.read_text()) != (1000 + count, version):
        raise ValueError(f"Rebuild the native image for {version}")
    if any(image.rglob("*.jar")) or any(image.rglob("modules")):
        raise ValueError("Refusing a desktop payload with a JVM distribution")
    output.mkdir(exist_ok=True, parents=True)
    for stale in output.glob("viptv-desktop-*"):
        stale.unlink()
    if platform.system() == "Windows":
        build_msi(image, output / native_installer_name("msi", version), version.split("+")[0])
    elif platform.system() == "Linux":
        dependencies = set(audit(image)["external_sonames"]) | set(audit(inputs)["external_sonames"])
        build_deb(image, output / native_installer_name("deb", version), dependencies)
        pack_image(str(image), str(output / native_installer_name("archive", version)))
    else:
        raise ValueError("No qualified native desktop package for this platform")
    shutil.copyfile(config, output / config.name)
    for file in sorted(output.glob("viptv-desktop-*")):
        print(f"{file.name}: {file.stat().st_size:,} bytes")


if __name__ == "__main__":
    build = ROOT / "composeApp/build"
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=build / "desktop-release")
    package(build / "native-image", parser.parse_args().output.resolve(), build / "native-image-input")
