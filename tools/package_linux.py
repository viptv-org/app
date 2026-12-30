"""Build the native Linux Debian package with the same install paths as the updater."""
from pathlib import Path
import os
import re
import shutil
import subprocess
import tempfile


DEPENDENCIES = {
    "ld-linux-x86-64.so.2": "libc6 (>= 2.34)",
    "libc.so.6": "libc6 (>= 2.34)",
    "libdl.so.2": "libc6 (>= 2.34)",
    "libm.so.6": "libc6 (>= 2.34)",
    "libpthread.so.0": "libc6 (>= 2.34)",
    "librt.so.1": "libc6 (>= 2.34)",
    "libstdc++.so.6": "libstdc++6 (>= 6.1)",
    "libgcc_s.so.1": "libgcc-s1 (>= 4.2)",
    "libGL.so.1": "libgl1",
    "libX11.so.6": "libx11-6",
    "libXext.so.6": "libxext6",
    "libXi.so.6": "libxi6",
    "libXrender.so.1": "libxrender1",
    "libXtst.so.6": "libxtst6",
    "libasound.so.2": "libasound2t64 | libasound2",
    "libdbus-1.so.3": "libdbus-1-3",
    "libdrm.so.2": "libdrm2",
    "libfreetype.so.6": "libfreetype6",
    "libfontconfig.so.1": "libfontconfig1",
    "libgnutls.so.30": "libgnutls30",
    "libva.so.2": "libva2",
    "libva-drm.so.2": "libva-drm2",
    "libva-x11.so.2": "libva-x11-2",
    "libvdpau.so.1": "libvdpau1",
    "libz.so.1": "zlib1g",
}
LAZILY_LOADED_BY_MPV = {
    "libasound2t64 | libasound2", "libdrm2", "libpulse0", "libva2", "libva-drm2", "libva-x11-2", "libvdpau1",
}


def package_dependencies(external_sonames):
    unknown = set(external_sonames) - DEPENDENCIES.keys()
    if unknown:
        raise SystemExit(f"Unmapped external libraries: {sorted(unknown)}; review official package ownership before packaging")
    return ", ".join(sorted({DEPENDENCIES[name] for name in external_sonames} | LAZILY_LOADED_BY_MPV))


def package_version(image):
    for config in sorted((image / "lib/app").glob("*.cfg")):
        found = re.search(r"-Dviptv\.version\.code=(\d+)", config.read_text())
        if found:
            return f"0.1.{int(found.group(1)) - 1000}"
    raise RuntimeError("The app image has no -Dviptv.version.code")


def build_deb(image, output, external_sonames):
    desktop = Path(__file__).resolve().parents[1] / "packaging/linux/VIPTV.desktop"
    with tempfile.TemporaryDirectory(dir=output.parent) as temporary:
        root = Path(temporary)
        root.chmod(0o755)
        app = root / "opt/viptv-experiment"
        shutil.copytree(image, app)
        menu = root / "usr/share/applications/org.viptv.VIPTV.desktop"
        menu.parent.mkdir(parents=True)
        shutil.copyfile(desktop, menu)
        icon = root / "usr/share/icons/hicolor/256x256/apps/org.viptv.app.png"
        icon.parent.mkdir(parents=True)
        os.link(app / "lib/VIPTV.png", icon)
        (root / "DEBIAN").mkdir()
        (root / "DEBIAN/control").write_text(
            "Package: viptv-experiment\n"
            f"Version: {package_version(image)}\n"
            "Section: video\n"
            "Priority: optional\n"
            "Architecture: amd64\n"
            "Maintainer: VIPTV <viptv-org@users.noreply.github.com>\n"
            f"Depends: {package_dependencies(external_sonames)}\n"
            "Description: VIPTV desktop media player\n"
        )
        subprocess.run(["dpkg-deb", "--root-owner-group", "-Zxz", "-z9", "--build", root, output],
                       check=True, env={**os.environ, "DPKG_DEB_THREADS_MAX": "2"})
