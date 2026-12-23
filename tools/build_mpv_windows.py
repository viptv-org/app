"""Build the pinned Windows x64 libmpv runtime and its dependency closure from source.

Every library comes from the version and checksum pinned below, and the build keeps
what the player decodes only: no encoders, no OCR, no speech filters, no disc or
device inputs. Run it inside an MSYS2 UCRT64 shell with gcc, nasm, pkgconf, meson,
ninja, cmake, autoconf, automake and libtool installed. It writes the runtime that
VIPTV_MPV_RUNTIME_DIR points at: flat DLLs, each dependency's licence texts, and
manifest.json with the SHA-256 of every byte.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time

ROOT = Path(__file__).resolve().parents[1]
BUILD_ROOT = ROOT / "build/mpv-windows"
PREFIX = BUILD_ROOT / "prefix"
RUNTIME = BUILD_ROOT / "runtime"
DOWNLOADS = BUILD_ROOT / "downloads"

SOURCES = [
    {"name": "zlib", "version": "1.3.1", "filename": "zlib-1.3.1.tar.gz",
     "url": "https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.gz",
     "sha256": "9a93b2b7dfdac77ceba5a558a580e74667dd6fede4585b91eefb60f03b72df23"},
    {"name": "libiconv", "version": "1.18", "filename": "libiconv-1.18.tar.gz",
     "url": "https://ftp.gnu.org/pub/gnu/libiconv/libiconv-1.18.tar.gz",
     "sha256": "3b08f5f4f9b4eb82f151a7040bfd6fe6c6fb922efe4b1659c66ea933276965e8"},
    {"name": "freetype", "version": "2.15.0", "filename": "freetype-2.15.0.tar.xz",
     "url": "https://downloads.sourceforge.net/project/freetype/freetype2/2.15.0/freetype-2.15.0.tar.xz",
     "sha256": "93cd47eb719c325107f2d3cf087d06299e944c3b48a40b55537302304dea1dd5"},
    {"name": "fribidi", "version": "1.0.18", "filename": "fribidi-1.0.18.tar.xz",
     "url": "https://github.com/fribidi/fribidi/releases/download/v1.0.18/fribidi-1.0.18.tar.xz",
     "sha256": "1de5e8073d035388b71d0b2d452b1da1f8caeea8a7702997b401fe1b6250727f"},
    {"name": "harfbuzz", "version": "15.2.0", "filename": "harfbuzz-15.2.0.tar.xz",
     "url": "https://github.com/harfbuzz/harfbuzz/releases/download/15.2.0/harfbuzz-15.2.0.tar.xz",
     "sha256": "e2ec49090744383cdbe7df808c1cedaafba06a97be8dc4211fe546ba585f12cb"},
    {"name": "libunibreak", "version": "6.1", "filename": "libunibreak-6.1.tar.gz",
     "url": "https://github.com/adah1972/libunibreak/releases/download/libunibreak_6_1/libunibreak-6.1.tar.gz",
     "sha256": "cc4de0099cf7ff05005ceabff4afed4c582a736abc38033e70fdac86335ce93f"},
    {"name": "libxml2", "version": "2.14.6", "filename": "libxml2-2.14.6.tar.xz",
     "url": "https://download.gnome.org/sources/libxml2/2.14/libxml2-2.14.6.tar.xz",
     "sha256": "7ce458a0affeb83f0b55f1f4f9e0e55735dbfc1a9de124ee86fb4a66b597203a"},
    {"name": "libass", "version": "0.17.5", "filename": "libass-0.17.5.tar.xz",
     "url": "https://github.com/libass/libass/releases/download/0.17.5/libass-0.17.5.tar.xz",
     "sha256": "2dca25c0e0c837ddf00b52011b3f82cac1e4ddd3ad018227806b0c2288864acc"},
    {"name": "dav1d", "version": "1.5.5", "filename": "dav1d-1.5.5.tar.xz",
     "url": "https://downloads.videolan.org/pub/videolan/dav1d/1.5.5/dav1d-1.5.5.tar.xz",
     "sha256": "ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e"},
    {"name": "uchardet", "version": "0.0.8", "filename": "uchardet-0.0.8.tar.xz",
     "url": "https://www.freedesktop.org/software/uchardet/releases/uchardet-0.0.8.tar.xz",
     "sha256": "e97a60cfc00a1c147a674b097bb1422abd9fa78a2d9ce3f3fdcc2e78a34ac5f0"},
    {"name": "nv-codec-headers", "version": "13.0.19.0", "filename": "nv-codec-headers-13.0.19.0.tar.gz",
     "url": "https://github.com/FFmpeg/nv-codec-headers/archive/refs/tags/n13.0.19.0.tar.gz",
     "sha256": "86d15d1a7c0ac73a0eafdfc57bebfeba7da8264595bf531cf4d8db1c22940116"},
    {"name": "libplacebo", "version": "7.387.0", "filename": "libplacebo-7.387.0.tar.gz",
     "url": "https://github.com/haasn/libplacebo/archive/refs/tags/v7.387.0.tar.gz",
     "sha256": "f9e62d3774a9c4cfd198ec3abaa88294aaade2e31c04d5ab02bcf4abc98b1df5"},
    {"name": "ffmpeg", "version": "9.1", "filename": "ffmpeg-9.1.tar.xz",
     "url": "https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz",
     "sha256": "1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433"},
    {"name": "mpv", "version": "0.42.0", "filename": "mpv-0.42.0.tar.gz",
     "url": "https://github.com/mpv-player/mpv/archive/refs/tags/v0.42.0.tar.gz",
     "sha256": "bcfebbfa2b65a6d88dc97ea18117831072373e38b5785a2afb874ed4df5070dd"},
]

COMPONENTS = {
    "zlib": {"label": "zlib", "licence": "Zlib", "source": "https://zlib.net/"},
    "libiconv": {"label": "GNU libiconv", "licence": "LGPL-2.1-or-later", "source": "https://www.gnu.org/software/libiconv/"},
    "freetype": {"label": "FreeType", "licence": "FTL OR GPL-2.0-or-later", "source": "https://freetype.org/"},
    "fribidi": {"label": "FriBidi", "licence": "LGPL-2.1-or-later", "source": "https://github.com/fribidi/fribidi"},
    "harfbuzz": {"label": "HarfBuzz", "licence": "MIT", "source": "https://github.com/harfbuzz/harfbuzz"},
    "libunibreak": {"label": "libunibreak", "licence": "Zlib", "source": "https://github.com/adah1972/libunibreak"},
    "libxml2": {"label": "libxml2", "licence": "MIT", "source": "https://gitlab.gnome.org/GNOME/libxml2"},
    "libass": {"label": "libass", "licence": "ISC", "source": "https://github.com/libass/libass"},
    "zimg": {"label": "zimg", "licence": "WTFPL", "source": "https://github.com/sekrit-twc/zimg"},
    "libdovi": {"label": "libdovi", "licence": "MIT", "source": "https://github.com/quietvoid/dovi_tool"},
    "dav1d": {"label": "dav1d", "licence": "BSD-2-Clause", "source": "https://code.videolan.org/videolan/dav1d"},
    "uchardet": {"label": "uchardet", "licence": "MPL-1.1 OR GPL-2.0-or-later OR LGPL-2.1-or-later",
                 "source": "https://www.freedesktop.org/wiki/Software/uchardet/"},
    "libplacebo": {"label": "libplacebo", "licence": "LGPL-2.1-or-later", "source": "https://github.com/haasn/libplacebo"},
    "ffmpeg": {"label": "FFmpeg", "licence": "GPL-2.0-or-later", "source": "https://ffmpeg.org/"},
    "mpv": {"label": "mpv", "licence": "GPL-2.0-or-later", "source": "https://github.com/mpv-player/mpv"},
}

PACKAGES = {
    "zimg": {"version": "3.0.6", "package_version": "3.0.6-3",
             "filename": "mingw-w64-ucrt-x86_64-zimg-3.0.6-3-any.pkg.tar.zst",
             "url": "https://repo.msys2.org/mingw/ucrt64/mingw-w64-ucrt-x86_64-zimg-3.0.6-3-any.pkg.tar.zst",
             "sha256": "add647f0b898696b7369098a0779e6df4499de20080b6888ada565ac987cef26"},
    "libdovi": {"version": "3.4.0", "package_version": "3.4.0-1",
                "filename": "mingw-w64-ucrt-x86_64-libdovi-3.4.0-1-any.pkg.tar.zst",
                "url": "https://repo.msys2.org/mingw/ucrt64/mingw-w64-ucrt-x86_64-libdovi-3.4.0-1-any.pkg.tar.zst",
                "sha256": "fd683eb03572f56db2cbdf0ffc2131bb93a21a0edbbda44862e3ef7eb98ebf00"},
}

ORDER = ["zlib", "libiconv", "freetype", "fribidi", "harfbuzz", "libunibreak", "libxml2", "libass", "zimg",
         "libdovi", "dav1d", "uchardet", "nv-codec-headers", "libplacebo", "ffmpeg", "mpv"]

LICENSE_GLOBS = {
    "ffmpeg": ("COPYING.GPLv2",),
}

VENDORED = {
    "jinja": {"version": "3.1.6", "filename": "jinja2-3.1.6.tar.gz", "source": "src", "target": "3rdparty/jinja/src",
              "url": "https://github.com/pallets/jinja/releases/download/3.1.6/jinja2-3.1.6.tar.gz",
              "sha256": "0137fb05990d35f1275a587e9aee6d56da821fc83491a0fb838183be43f66d6d"},
    "markupsafe": {"version": "3.0.4", "filename": "markupsafe-3.0.4.tar.gz", "source": "src",
                   "target": "3rdparty/markupsafe/src",
                   "url": "https://github.com/pallets/markupsafe/releases/download/3.0.4/markupsafe-3.0.4.tar.gz",
                   "sha256": "2e9ad7dd851bf45fab9f75cbff4cb493fee9979e8d8c7c9c3ee119022518edd6"},
    "vulkan-headers": {"version": "74d8a6cb930c68ef617b202c3ff3c59d919e086b",
                       "filename": "Vulkan-Headers-74d8a6cb.tar.gz", "source": ".", "target": "3rdparty/Vulkan-Headers",
                       "url": "https://github.com/KhronosGroup/Vulkan-Headers/archive/74d8a6cb930c68ef617b202c3ff3c59d919e086b.tar.gz",
                       "sha256": "75967a8288ff16044a86d1af462b96d2e75c435937efb75f2bb4102ab0382f29"},
    "fast-float": {"version": "97b54ca9e75f5303507699d27c6b4f4efe4641a1", "filename": "fast_float-97b54ca9.tar.gz",
                   "source": ".", "target": "3rdparty/fast_float",
                   "url": "https://github.com/fastfloat/fast_float/archive/97b54ca9e75f5303507699d27c6b4f4efe4641a1.tar.gz",
                   "sha256": "2b132274539286e41f37857cac22aa8441d21bd86d55de825a3342b149f66801"},
}

MESON_COMMON = [
    "--libdir=lib", "--buildtype=release", "--default-library=shared", "--wrap-mode=nodownload",
]

FFMPEG_OPTIONS = [
    "--arch=x86_64", "--target-os=mingw32",
    "--enable-shared", "--disable-static", "--disable-doc", "--disable-debug",
    "--disable-encoders", "--disable-muxers", "--disable-devices", "--disable-avdevice",
    "--disable-autodetect",
    "--enable-zlib", "--enable-iconv", "--enable-libdav1d", "--enable-libzimg", "--enable-libxml2",
    "--enable-schannel", "--enable-d3d11va", "--enable-dxva2", "--enable-d3d12va",
    "--enable-ffnvcodec", "--enable-nvdec", "--enable-cuvid",
    "--enable-gpl", "--extra-libs=-liconv",
    "--disable-libass", "--disable-alsa", "--disable-libdrm", "--disable-sdl2", "--disable-xlib",
    "--disable-vaapi", "--disable-vdpau", "--disable-vulkan",
]

MPV_OPTIONS = [
    "-Dbuild-date=false", "-Dgpl=true", "-Dlibmpv=true", "-Dcplayer=true", "-Dtests=false", "-Dfuzzers=false",
    "-Dlua=disabled", "-Djavascript=disabled", "-Dcplugins=disabled",
    "-Dlibarchive=disabled", "-Dlibbluray=disabled", "-Dcdda=disabled", "-Ddvda=disabled", "-Ddvdnav=disabled",
    "-Ddvbin=disabled", "-Drubberband=disabled", "-Dlcms2=disabled", "-Dvapoursynth=disabled",
    "-Dzimg=enabled", "-Djpeg=disabled", "-Dsubrandr=disabled", "-Duchardet=enabled", "-Diconv=enabled",
    "-Dzlib=enabled", "-Dlibcurl=disabled", "-Dlibavdevice=disabled",
    "-Dvulkan=disabled", "-Dshaderc=disabled", "-Dspirv-cross=disabled", "-Dvdpau=disabled", "-Dvaapi=disabled",
    "-Dcaca=disabled", "-Dsixel=disabled", "-Dxv=disabled", "-Dx11=disabled", "-Dx11-clipboard=disabled",
    "-Dwayland=disabled", "-Ddrm=disabled", "-Dgbm=disabled", "-Degl=disabled", "-Dgl=enabled", "-Dplain-gl=enabled",
    "-Dgl-win32=auto", "-Dgl-dxinterop=auto", "-Dgl-dxinterop-d3d9=disabled",
    "-Dgl-cocoa=disabled", "-Dgl-x11=disabled",
    "-Degl-x11=disabled", "-Degl-wayland=disabled", "-Degl-drm=disabled", "-Degl-android=disabled",
    "-Degl-angle=disabled", "-Degl-angle-lib=disabled", "-Degl-angle-win32=disabled",
    "-Dalsa=disabled", "-Djack=disabled", "-Dpulse=disabled", "-Dpipewire=disabled",
    "-Dsdl2-audio=disabled", "-Dsdl2-video=disabled", "-Dsdl2-gamepad=disabled",
    "-Doss-audio=disabled", "-Dsndio=disabled", "-Dopenal=disabled",
    "-Daudiounit=disabled", "-Daudiotrack=disabled", "-Daaudio=disabled", "-Dopensles=disabled",
    "-Dwasapi=enabled", "-Dcoreaudio=disabled", "-Davfoundation=disabled", "-Dcocoa=disabled",
    "-Dmacos-touchbar=disabled", "-Dmacos-media-player=disabled", "-Dmacos-cocoa-cb=disabled",
    "-Dswift-build=disabled", "-Dvideotoolbox-gl=disabled", "-Dvideotoolbox-pl=disabled", "-Dios-gl=disabled",
    "-Dandroid-media-ndk=disabled", "-Dcuda-hwaccel=enabled", "-Dcuda-interop=enabled",
    "-Dd3d-hwaccel=enabled", "-Dd3d9-hwaccel=disabled", "-Dd3d11=disabled", "-Ddirect3d=disabled",
    "-Damf=disabled", "-Ddmabuf-wayland=disabled", "-Dwin32-threads=enabled", "-Duwp=disabled",
    "-Dvector=disabled", "-Dwin32-smtc=disabled",
    "-Dhtml-build=disabled", "-Dmanpage-build=disabled", "-Dpdf-build=disabled",
]


def file_sha256(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def patches():
    return sorted((ROOT / "tools/windows-mpv").glob("*.patch"))


def fingerprint():
    payload = {"sources": SOURCES, "vendored": VENDORED, "packages": PACKAGES,
               "patches": {path.name: file_sha256(path) for path in patches()},
               "script": file_sha256(Path(__file__)),
               "inputs": {name: file_sha256(ROOT / name) for name in
                          ("native/mpv/LICENSE.GPL", "native/mpv/LICENSE.LGPL", "native/mpv/NOTICE.txt")}}
    return hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


def native(value):
    return str(value).replace("\\", "/")


def run(command, cwd=None, env=None):
    argument = [native(part) for part in command]
    print("+ " + " ".join(argument), flush=True)
    subprocess.run(argument, cwd=cwd, env=env, check=True)


def download(source, directory):
    target = Path(directory) / source["filename"]
    if target.is_file() and file_sha256(target) == source["sha256"]:
        return target
    Path(directory).mkdir(parents=True, exist_ok=True)
    partial = target.with_name(target.name + ".part")
    print(f"downloading {source['url']}", flush=True)
    run(["curl", "-fsSL", "--retry", "3", "--retry-delay", "2", "-o", partial, source["url"]])
    digest = file_sha256(partial)
    assert digest == source["sha256"], f"{source['name']} sha256 {digest} != pinned {source['sha256']}"
    partial.replace(target)
    return target


def extract(archive, destination):
    destination.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive) as tar:
        try:
            tar.extractall(destination, filter="data")
        except TypeError:
            tar.extractall(destination)
    tops = [path for path in destination.iterdir() if path.is_dir()]
    assert len(tops) == 1, tops
    return tops[0]


def tool_env(prefix):
    env = dict(os.environ)
    pkgconfig = native(prefix / "lib/pkgconfig")
    env["PKG_CONFIG_PATH"] = pkgconfig
    env["PKG_CONFIG_LIBDIR"] = pkgconfig
    env["CPPFLAGS"] = f"-I{native(prefix / 'include')}"
    env["LDFLAGS"] = f"-L{native(prefix / 'lib')}"
    env["CFLAGS"] = "-O2"
    env["CXXFLAGS"] = "-O2"
    env["PATH"] = os.pathsep.join([native(prefix / "bin"), native(prefix / "lib"), env.get("PATH", "")])
    return env


def configure_script(source, build):
    # A drive letter in $0 reaches autoconf's PATH-separated aux-file search, which splits it at the colon.
    relative = os.path.relpath(source / "configure", build)
    return native(relative)


def configure_build(ctx, source, options):
    build = ctx["work"] / (source.name + "-build")
    build.mkdir(parents=True, exist_ok=True)
    run(["sh", configure_script(source, build), f"--prefix={ctx['prefix']}",
         f"--libdir={ctx['prefix'] / 'lib'}", *options], cwd=build, env=ctx["env"])
    run(["make", f"-j{ctx['jobs']}"], cwd=build, env=ctx["env"])
    run(["make", "install"], cwd=build, env=ctx["env"])


def meson_build(ctx, source, options):
    build = ctx["work"] / (source.name + "-build")
    run(["meson", "setup", str(build), str(source), f"--prefix={ctx['prefix']}", *MESON_COMMON, *options],
        env=ctx["env"])
    run(["meson", "install", "-C", str(build)], env=ctx["env"])


def collect_licenses(ctx, name, source):
    licenses = ctx["prefix"] / "licenses"
    licenses.mkdir(parents=True, exist_ok=True)
    wanted = tuple(pattern.lower() for pattern in LICENSE_GLOBS.get(name, ("licen*", "copying*", "copyright*")))
    for path in sorted(source.iterdir()):
        if not path.is_file() or path.stat().st_size > 600_000:
            continue
        lowered = path.name.lower()
        if any(lowered.startswith(prefix.rstrip("*")) for prefix in wanted):
            shutil.copy2(path, licenses / f"{name}-{path.name}")


def build_zlib(ctx, source):
    run(["make", "-f", "win32/Makefile.gcc", "libz.a", f"-j{ctx['jobs']}"], cwd=source, env=ctx["env"])
    include = ctx["prefix"] / "include"
    library = ctx["prefix"] / "lib"
    include.mkdir(parents=True, exist_ok=True)
    library.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source / "zlib.h", include / "zlib.h")
    shutil.copy2(source / "zconf.h", include / "zconf.h")
    shutil.copy2(source / "libz.a", library / "libz.a")
    (ctx["prefix"] / "lib/pkgconfig").mkdir(parents=True, exist_ok=True)
    (ctx["prefix"] / "lib/pkgconfig/zlib.pc").write_text(
        "prefix=${pcfiledir}/../..\n"
        "libdir=${prefix}/lib\nincludedir=${prefix}/include\n\n"
        "Name: zlib\nDescription: zlib compression library\nVersion: 1.3.1\n"
        "Libs: -L${libdir} -lz\nCflags: -I${includedir}\n"
    )


def build_libiconv(ctx, source):
    configure_build(ctx, source, ["--enable-shared", "--disable-static", "--disable-nls"])


def build_freetype(ctx, source):
    configure_build(ctx, source, [
        "--enable-shared", "--disable-static",
        "--with-zlib=no", "--with-bzip2=no", "--with-png=no", "--with-brotli=no", "--with-harfbuzz=no",
    ])


def build_fribidi(ctx, source):
    meson_build(ctx, source, ["-Ddocs=false", "-Dtests=false", "-Dbin=false"])


def build_harfbuzz(ctx, source):
    meson_build(ctx, source, [
        "-Dfreetype=enabled", "-Dglib=disabled", "-Dgobject=disabled", "-Dcairo=disabled", "-Dchafa=disabled",
        "-Dicu=disabled", "-Dgraphite=disabled", "-Dgraphite2=disabled", "-Dfontations=disabled",
        "-Dcoretext=disabled", "-Dgdi=disabled", "-Ddirectwrite=disabled", "-Dpng=disabled", "-Dzlib=disabled",
        "-Dtests=disabled", "-Dintrospection=disabled", "-Ddocs=disabled", "-Ddoc_tests=false",
        "-Dutilities=disabled", "-Dbenchmark=disabled", "-Dsubset=disabled", "-Draster=disabled",
        "-Dvector=disabled", "-Dgpu=disabled", "-Dgpu_demo=disabled",
    ])


def build_libunibreak(ctx, source):
    configure_build(ctx, source, ["--enable-shared", "--disable-static"])


def build_libxml2(ctx, source):
    build = ctx["work"] / (source.name + "-build")
    build.mkdir(parents=True, exist_ok=True)
    run(["sh", configure_script(source, build), f"--prefix={ctx['prefix']}", f"--libdir={ctx['prefix'] / 'lib'}",
         "--enable-shared", "--disable-static", "--without-python", "--without-lzma", "--without-iconv",
         "--without-zlib", "--without-http", "--without-catalog", "--without-debug"], cwd=build, env=ctx["env"])
    run(["make", f"-j{ctx['jobs']}", "libxml2.la"], cwd=build, env=ctx["env"])
    run(["make", "install-libLTLIBRARIES", "install-data"], cwd=build, env=ctx["env"])
    pkgconfig = ctx["prefix"] / "lib/pkgconfig"
    pkgconfig.mkdir(parents=True, exist_ok=True)
    target = pkgconfig / "libxml-2.0.pc"
    shutil.copy2(build / "libxml-2.0.pc", target)
    target.write_text("\n".join(
        "Cflags: -I${includedir} -I${includedir}/libxml2" if line.startswith("Cflags:") else line
        for line in target.read_text().splitlines()) + "\n")


def build_libass(ctx, source):
    meson_build(ctx, source, [
        "-Dasm=enabled", "-Dfontconfig=disabled", "-Ddirectwrite=enabled", "-Dlibunibreak=enabled",
        "-Dtest=disabled", "-Dcompare=disabled", "-Dprofile=disabled", "-Dfuzz=disabled", "-Dcheckasm=disabled",
    ])


def install_package(ctx, name):
    entry = PACKAGES[name]
    archive = download({"name": name, "url": entry["url"], "filename": entry["filename"],
                        "sha256": entry["sha256"]}, DOWNLOADS)
    unpacked = ctx["work"] / (name + "-package")
    shutil.rmtree(unpacked, ignore_errors=True)
    unpacked.mkdir(parents=True)
    run(["sh", "-c", f"zstd -dc '{native(archive)}' | tar xf - -C '{native(unpacked)}'"])
    root = unpacked / "ucrt64"
    for directory in ("bin", "lib", "include", "lib/pkgconfig", "licenses"):
        (ctx["prefix"] / directory).mkdir(parents=True, exist_ok=True)
    for path in sorted((root / "bin").glob("*.dll")):
        shutil.copy2(path, ctx["prefix"] / "bin" / path.name)
    for path in sorted((root / "lib").iterdir()):
        if path.is_file() and path.name.endswith((".a", ".dll.a")):
            shutil.copy2(path, ctx["prefix"] / "lib" / path.name)
    for path in sorted((root / "include").iterdir()):
        if path.is_file():
            shutil.copy2(path, ctx["prefix"] / "include" / path.name)
    for path in sorted((root / "lib/pkgconfig").glob("*.pc")):
        text = re.sub(r"(?m)^prefix=.*$", "prefix=" + native(ctx["prefix"]), path.read_text())
        (ctx["prefix"] / "lib/pkgconfig" / path.name).write_text(text)
    for directory in ("share/doc", "share/licenses"):
        for path in sorted((root / directory / name).glob("*")):
            if path.is_file() and path.name.lower().startswith(("copying", "licen")):
                shutil.copy2(path, ctx["prefix"] / "licenses" / f"{name}-{path.name}")


def build_dav1d(ctx, source):
    meson_build(ctx, source, [
        "-Denable_asm=true", "-Denable_tools=false", "-Denable_examples=false", "-Denable_tests=false",
        "-Denable_docs=false",
    ])


def build_uchardet(ctx, source):
    build = ctx["work"] / "uchardet-build"
    run(["cmake", "-G", "Ninja", "-S", str(source), "-B", str(build), f"-DCMAKE_INSTALL_PREFIX={ctx['prefix']}",
         "-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_INSTALL_LIBDIR=lib", "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
         "-DCMAKE_C_COMPILER=gcc", "-DCMAKE_CXX_COMPILER=g++",
         "-DBUILD_BINARY=OFF", "-DBUILD_SHARED_LIBS=ON", "-DBUILD_STATIC=OFF"], env=ctx["env"])
    run(["cmake", "--build", str(build), "--parallel", ctx["jobs"]], env=ctx["env"])
    run(["cmake", "--install", str(build)], env=ctx["env"])


def build_nv_codec_headers(ctx, source):
    run(["make", f"PREFIX={ctx['prefix']}", "install"], cwd=source, env=ctx["env"])


def stage_vendored(ctx, name, tree):
    entry = VENDORED[name]
    archive = download(entry, DOWNLOADS)
    staging = ctx["work"] / (name + "-vendored")
    shutil.rmtree(staging, ignore_errors=True)
    unpacked = extract(archive, staging)
    target = tree / entry["target"]
    shutil.rmtree(target, ignore_errors=True)
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(unpacked / entry["source"], target)


def build_libplacebo(ctx, source):
    for name in VENDORED:
        stage_vendored(ctx, name, source)
    meson_build(ctx, source, [
        "-Dvulkan=disabled", "-Dvk-proc-addr=disabled", "-Dopengl=disabled", "-Dgl-proc-addr=disabled",
        "-Dd3d11=disabled", "-Dglslang=disabled", "-Dshaderc=disabled", "-Dlcms=disabled", "-Ddovi=enabled",
        "-Dlibdovi=enabled", "-Ddemos=false", "-Dtests=false", "-Dbench=false", "-Dfuzz=false",
        "-Dunwind=disabled", "-Dxxhash=disabled",
    ])
    for directory in (source / "3rdparty/Vulkan-Headers/include").iterdir():
        target = ctx["prefix"] / "include" / directory.name
        shutil.rmtree(target, ignore_errors=True)
        shutil.copytree(directory, target)


def build_ffmpeg(ctx, source):
    build = ctx["work"] / "ffmpeg-build"
    build.mkdir(parents=True, exist_ok=True)
    run(["sh", configure_script(source, build), f"--prefix={ctx['prefix']}",
         f"--extra-cflags=-I{native(ctx['prefix'] / 'include')}",
         f"--extra-ldflags=-L{native(ctx['prefix'] / 'lib')}",
         *FFMPEG_OPTIONS], cwd=build, env=ctx["env"])
    run(["make", f"-j{ctx['jobs']}"], cwd=build, env=ctx["env"])
    run(["make", "install"], cwd=build, env=ctx["env"])


def build_mpv(ctx, source):
    meson_build(ctx, source, MPV_OPTIONS)


BUILDERS = {
    "zlib": build_zlib,
    "libiconv": build_libiconv,
    "freetype": build_freetype,
    "fribidi": build_fribidi,
    "harfbuzz": build_harfbuzz,
    "libunibreak": build_libunibreak,
    "libxml2": build_libxml2,
    "libass": build_libass,
    "dav1d": build_dav1d,
    "uchardet": build_uchardet,
    "nv-codec-headers": build_nv_codec_headers,
    "libplacebo": build_libplacebo,
    "ffmpeg": build_ffmpeg,
    "mpv": build_mpv,
}


def imports(objdump, library):
    output = subprocess.check_output([objdump, "-p", str(library)], text=True, errors="replace")
    return re.findall(r"DLL Name:\s*(\S+)", output)


def system_libraries():
    root = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32"
    names = {}
    for item in root.glob("*.dll"):
        names[item.name.lower()] = item.name
    return names


def installed_dlls(prefix):
    available = {}
    for directory in (prefix / "bin", prefix / "lib"):
        for path in directory.glob("*.dll"):
            available[path.name.lower()] = path
    return available


def source_versions():
    sources = {source["name"]: source for source in SOURCES}
    versions = []
    for name in ORDER:
        if name in PACKAGES:
            entry = PACKAGES[name]
            versions.append(f"{name} {entry['version']} (MSYS2 mingw-w64-ucrt-x86_64-{name} {entry['package_version']})")
        else:
            versions.append(f"{name} {sources[name]['version']}")
    return versions


def stage(prefix, output):
    sources_by_name = {source["name"]: source for source in SOURCES}
    available = installed_dlls(prefix)
    library = available.get("libmpv-2.dll")
    assert library is not None, "the mpv build did not install libmpv-2.dll"
    objdump = shutil.which("objdump")
    assert objdump, "objdump from binutils is required to walk the DLL closure"
    system = system_libraries()
    files, external, pending = {}, set(), [library]
    while pending:
        current = pending.pop()
        if current.name.lower() in files:
            continue
        files[current.name.lower()] = current
        for dependency in imports(objdump, current):
            key = dependency.lower()
            if key in files:
                continue
            if key in available:
                pending.append(available[key])
            elif key.startswith(("api-ms-", "ext-ms-")) or key in system:
                external.add(system.get(key, dependency))
            else:
                raise SystemExit(f"unresolved dependency {dependency} of {current.name}")
    output.parent.mkdir(parents=True, exist_ok=True)
    stage_dir = output.parent / (".runtime-stage-" + str(os.getpid()))
    shutil.rmtree(stage_dir, ignore_errors=True)
    stage_dir.mkdir(parents=True)
    for path in sorted(files.values(), key=lambda item: item.name.lower()):
        shutil.copy2(path, stage_dir / path.name)
    for name in ("LICENSE.GPL", "LICENSE.LGPL", "NOTICE.txt"):
        shutil.copy2(ROOT / "native/mpv" / name, stage_dir / name)
    components = []
    licenses = prefix / "licenses"
    for name in ORDER:
        if name not in COMPONENTS:
            continue
        entry = COMPONENTS[name]
        version = PACKAGES[name]["version"] if name in PACKAGES else sources_by_name[name]["version"]
        copied = []
        for path in sorted(licenses.glob(f"{name}-*")):
            target = stage_dir / path.name
            shutil.copy2(path, target)
            copied.append(target.name)
        if not copied:
            raise SystemExit(f"{name} shipped without a licence text")
        components.append({
            "name": name, "label": entry["label"], "version": version,
            "licence": entry["licence"], "source": entry["source"], "license_files": copied,
        })
    manifest = {
        "library": library.name,
        "abi_major": 2,
        "platform": "win32-x86-64",
        "origin": "pinned source build for Windows x64; MSVC and Direct3D runtime from the host, "
                  "SChannel for TLS, MSYS2 UCRT64 runtime DLLs beside the library",
        "upstream": "https://github.com/mpv-player/mpv",
        "source_versions": source_versions(),
        "components": components,
        "system_libraries": sorted(external, key=str.lower),
    }
    manifest["files"] = {path.name: file_sha256(path) for path in sorted(stage_dir.iterdir()) if path.is_file()}
    (stage_dir / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    if output.exists():
        shutil.rmtree(output)
    stage_dir.rename(output)
    dlls = [name for name in manifest["files"] if name.lower().endswith(".dll")]
    total = sum(path.stat().st_size for path in output.iterdir() if path.is_file())
    print(f"Staged {manifest['library']}: {len(dlls)} DLLs, {len(manifest['files'])} files, "
          f"{total / (1 << 20):.1f} MiB at {output}")
    return manifest


TOOLCHAIN_RUNTIME = ("libwinpthread-1.dll", "libgcc_s_seh-1.dll", "libstdc++-6.dll")


def copy_toolchain_runtime(prefix):
    gcc = shutil.which("gcc")
    if not gcc:
        return
    binary = Path(gcc).resolve().parent
    target = prefix / "bin"
    target.mkdir(parents=True, exist_ok=True)
    for name in TOOLCHAIN_RUNTIME:
        source = binary / name
        if source.is_file() and not (target / name).is_file():
            shutil.copy2(source, target / name)


def ensure(force=False):
    key = fingerprint()
    marker = BUILD_ROOT / "fingerprint"
    if not force and marker.is_file() and marker.read_text().strip() == key and (PREFIX / "bin/libmpv-2.dll").is_file():
        print(f"Windows mpv runtime: reusing {PREFIX}", flush=True)
        return PREFIX
    shutil.rmtree(PREFIX, ignore_errors=True)
    shutil.rmtree(BUILD_ROOT / "work", ignore_errors=True)
    PREFIX.mkdir(parents=True, exist_ok=True)
    ctx = {"prefix": PREFIX, "work": BUILD_ROOT / "work",
           "env": tool_env(PREFIX), "jobs": str(min(8, os.cpu_count() or 1))}
    copy_toolchain_runtime(PREFIX)
    sources = {source["name"]: source for source in SOURCES}
    for name in ORDER:
        started = time.monotonic()
        if name in PACKAGES:
            print(f"installing {name} {PACKAGES[name]['package_version']}", flush=True)
            install_package(ctx, name)
            print(f"installed {name} in {time.monotonic() - started:.1f}s", flush=True)
            continue
        source = sources[name]
        archive = download(source, DOWNLOADS)
        work = ctx["work"] / (name + "-source")
        shutil.rmtree(work, ignore_errors=True)
        tree = extract(archive, work)
        print(f"building {name} {source['version']}", flush=True)
        for patch in patches() if name == "mpv" else ():
            run(["patch", "-p1", "-i", native(patch)], cwd=tree, env=ctx["env"])
        BUILDERS[name](ctx, tree)
        collect_licenses(ctx, name, tree)
        print(f"built {name} {source['version']} in {time.monotonic() - started:.1f}s", flush=True)
        shutil.rmtree(work, ignore_errors=True)
    shutil.rmtree(ctx["work"], ignore_errors=True)
    marker.write_text(key + "\n")
    return PREFIX


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fingerprint", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--check-sources", action="store_true")
    parser.add_argument("--output", type=Path, default=RUNTIME, help="Runtime directory to write")
    parser.add_argument("--prefix-only", action="store_true", help="Build the prefix without staging the runtime")
    args = parser.parse_args()
    if args.fingerprint:
        print(fingerprint())
        return
    if args.check_sources:
        for source in [*SOURCES, *VENDORED.values()]:
            download(source, DOWNLOADS)
            print(f"{source['filename']} {source['sha256'][:12]}")
        return
    started = time.monotonic()
    prefix = ensure(force=args.force)
    print(f"build prefix ready in {time.monotonic() - started:.0f}s", flush=True)
    if args.prefix_only:
        return
    stage(prefix, args.output.resolve())
    tools = BUILD_ROOT / "tools"
    shutil.rmtree(tools, ignore_errors=True)
    tools.mkdir(parents=True)
    for name in ("ffmpeg.exe", "ffprobe.exe", "mpv.exe"):
        source = prefix / "bin" / name
        if source.is_file():
            shutil.copy2(source, tools / name)


if __name__ == "__main__":
    main()
