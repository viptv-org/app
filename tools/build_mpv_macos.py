"""Build the macOS libmpv runtime and its dependency closure from pinned sources.

Every library is built for the deployment floor in tools/macos-deployment-target.txt,
so nothing in the bundled closure needs a newer macOS than the app declares. Needs
Xcode command line tools plus meson, ninja, pkgconf, autoconf, automake, libtool and gettext.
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
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
FLOOR_FILE = ROOT / "tools/macos-deployment-target.txt"
BUILD_ROOT = ROOT / "build/mpv-macos"

SOURCES = [
    {"name": "freetype", "label": "FreeType", "licence": "FreeType License", "source": "https://gitlab.freedesktop.org/freetype/freetype", "version": "2.15.0", "filename": "freetype-2.15.0.tar.xz",
     "url": "https://downloads.sourceforge.net/project/freetype/freetype2/2.15.0/freetype-2.15.0.tar.xz",
     "sha256": "93cd47eb719c325107f2d3cf087d06299e944c3b48a40b55537302304dea1dd5"},
    {"name": "fribidi", "label": "FriBidi", "licence": "GNU Lesser General Public License v2.1", "source": "https://github.com/fribidi/fribidi", "version": "1.0.18", "filename": "fribidi-1.0.18.tar.xz",
     "url": "https://github.com/fribidi/fribidi/releases/download/v1.0.18/fribidi-1.0.18.tar.xz",
     "sha256": "1de5e8073d035388b71d0b2d452b1da1f8caeea8a7702997b401fe1b6250727f"},
    {"name": "harfbuzz", "label": "HarfBuzz", "licence": "Old MIT License", "source": "https://github.com/harfbuzz/harfbuzz", "version": "15.2.0", "filename": "harfbuzz-15.2.0.tar.xz",
     "url": "https://github.com/harfbuzz/harfbuzz/releases/download/15.2.0/harfbuzz-15.2.0.tar.xz",
     "sha256": "e2ec49090744383cdbe7df808c1cedaafba06a97be8dc4211fe546ba585f12cb"},
    {"name": "libunibreak", "label": "libunibreak", "licence": "zlib License", "source": "https://github.com/adah1972/libunibreak", "version": "6.1", "filename": "libunibreak-6.1.tar.gz",
     "url": "https://github.com/adah1972/libunibreak/releases/download/libunibreak_6_1/libunibreak-6.1.tar.gz",
     "sha256": "cc4de0099cf7ff05005ceabff4afed4c582a736abc38033e70fdac86335ce93f"},
    {"name": "libpng", "label": "libpng", "licence": "libpng License", "source": "https://github.com/pnggroup/libpng", "version": "1.6.59", "filename": "libpng-1.6.59.tar.xz",
     "url": "https://downloads.sourceforge.net/project/libpng/libpng16/1.6.59/libpng-1.6.59.tar.xz",
     "sha256": "d80dd2a38a37f803cb9b6ac7b14bd6e74ddc3b654780a8380bdf93523fdb4389"},
    {"name": "libxml2", "label": "libxml2", "licence": "MIT License", "source": "https://gitlab.gnome.org/GNOME/libxml2", "version": "2.14.6", "filename": "libxml2-2.14.6.tar.xz",
     "url": "https://download.gnome.org/sources/libxml2/2.14/libxml2-2.14.6.tar.xz",
     "sha256": "7ce458a0affeb83f0b55f1f4f9e0e55735dbfc1a9de124ee86fb4a66b597203a"},
    {"name": "libass", "label": "libass", "licence": "ISC License", "source": "https://github.com/libass/libass", "version": "0.17.5", "filename": "libass-0.17.5.tar.xz",
     "url": "https://github.com/libass/libass/releases/download/0.17.5/libass-0.17.5.tar.xz",
     "sha256": "2dca25c0e0c837ddf00b52011b3f82cac1e4ddd3ad018227806b0c2288864acc"},
    {"name": "zimg", "label": "zimg", "licence": "WTFPL", "source": "https://github.com/sekrit-twc/zimg", "version": "3.0.6", "filename": "zimg-3.0.6.tar.gz",
     "url": "https://github.com/sekrit-twc/zimg/archive/refs/tags/release-3.0.6.tar.gz",
     "sha256": "be89390f13a5c9b2388ce0f44a5e89364a20c1c57ce46d382b1fcc3967057577"},
    {"name": "aribb24", "label": "aribb24", "licence": "GNU Lesser General Public License v3", "source": "https://github.com/nkoriyama/aribb24", "version": "1.0.3", "filename": "aribb24-1.0.3.tar.gz",
     "url": "https://github.com/nkoriyama/aribb24/archive/refs/tags/v1.0.3.tar.gz",
     "sha256": "f61560738926e57f9173510389634d8c06cabedfa857db4b28fb7704707ff128"},
    {"name": "uchardet", "label": "uchardet", "licence": "Mozilla Public License 1.1 or GNU Lesser General Public License v2.1", "source": "https://www.freedesktop.org/wiki/Software/uchardet/", "version": "0.0.8", "filename": "uchardet-0.0.8.tar.xz",
     "url": "https://www.freedesktop.org/software/uchardet/releases/uchardet-0.0.8.tar.xz",
     "sha256": "e97a60cfc00a1c147a674b097bb1422abd9fa78a2d9ce3f3fdcc2e78a34ac5f0"},
    {"name": "dav1d", "label": "dav1d", "licence": "BSD 2-Clause License", "source": "https://code.videolan.org/videolan/dav1d", "version": "1.5.5", "filename": "dav1d-1.5.5.tar.xz",
     "url": "https://downloads.videolan.org/pub/videolan/dav1d/1.5.5/dav1d-1.5.5.tar.xz",
     "sha256": "ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e"},
    {"name": "zvbi", "label": "zvbi", "licence": "GPL-2.0-or-later AND BSD-2-Clause AND LGPL-2.1-or-later AND MIT", "source": "https://github.com/zapping-vbi/zvbi", "version": "0.2.46", "filename": "zvbi-0.2.46.tar.gz",
     "url": "https://github.com/zapping-vbi/zvbi/archive/refs/tags/v0.2.46.tar.gz",
     "sha256": "817a26118e2654155ee761cd39414885986a4315fdb6617af5314090ddfffd10"},
    {"name": "openssl", "label": "OpenSSL", "licence": "Apache License 2.0", "source": "https://github.com/openssl/openssl", "version": "3.5.4", "filename": "openssl-3.5.4.tar.gz",
     "url": "https://github.com/openssl/openssl/releases/download/openssl-3.5.4/openssl-3.5.4.tar.gz",
     "sha256": "967311f84955316969bdb1d8d4b983718ef42338639c621ec4c34fddef355e99"},
    {"name": "ffmpeg", "label": "FFmpeg", "licence": "GNU General Public License v2", "source": "https://ffmpeg.org", "version": "9.1", "filename": "ffmpeg-9.1.tar.xz",
     "url": "https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz",
     "sha256": "1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433"},
    {"name": "libplacebo", "label": "libplacebo", "licence": "GNU Lesser General Public License v2.1", "source": "https://github.com/haasn/libplacebo", "version": "7.387.0", "filename": "libplacebo-7.387.0.tar.gz",
     "url": "https://github.com/haasn/libplacebo/archive/refs/tags/v7.387.0.tar.gz",
     "sha256": "f9e62d3774a9c4cfd198ec3abaa88294aaade2e31c04d5ab02bcf4abc98b1df5"},
    {"name": "mpv", "label": "mpv", "licence": "GNU General Public License v2", "source": "https://github.com/mpv-player/mpv", "version": "0.42.0", "filename": "mpv-0.42.0.tar.gz",
     "url": "https://github.com/mpv-player/mpv/archive/refs/tags/v0.42.0.tar.gz",
     "sha256": "bcfebbfa2b65a6d88dc97ea18117831072373e38b5785a2afb874ed4df5070dd"},
]

VENDORED = {
    "jinja": {"version": "3.1.6", "filename": "jinja2-3.1.6.tar.gz", "source": "src", "target": "3rdparty/jinja/src",
              "url": "https://github.com/pallets/jinja/releases/download/3.1.6/jinja2-3.1.6.tar.gz",
              "sha256": "0137fb05990d35f1275a587e9aee6d56da821fc83491a0fb838183be43f66d6d"},
    "markupsafe": {"version": "3.0.4", "filename": "markupsafe-3.0.4.tar.gz", "source": "src", "target": "3rdparty/markupsafe/src",
                   "url": "https://github.com/pallets/markupsafe/releases/download/3.0.4/markupsafe-3.0.4.tar.gz",
                   "sha256": "2e9ad7dd851bf45fab9f75cbff4cb493fee9979e8d8c7c9c3ee119022518edd6"},
    "vulkan-headers": {"version": "74d8a6cb930c68ef617b202c3ff3c59d919e086b", "filename": "Vulkan-Headers-74d8a6cb.tar.gz",
                       "source": ".", "target": "3rdparty/Vulkan-Headers",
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

MPV_OPTIONS = [
    "-Dbuild-date=false", "-Dgpl=true", "-Dlibmpv=true", "-Dcplayer=true", "-Dtests=false", "-Dfuzzers=false",
    "-Dlua=disabled", "-Djavascript=disabled", "-Dcplugins=disabled",
    "-Dlibarchive=disabled", "-Dlibbluray=disabled", "-Dcdda=disabled", "-Ddvda=disabled", "-Ddvdnav=disabled",
    "-Ddvbin=disabled", "-Drubberband=disabled", "-Dlcms2=disabled",
    "-Dvapoursynth=disabled", "-Dzimg=disabled", "-Djpeg=disabled", "-Dsubrandr=disabled", "-Duchardet=enabled",
    "-Dlibcurl=disabled", "-Dlibavdevice=disabled", "-Diconv=auto", "-Dzlib=auto",
    "-Dvulkan=disabled", "-Dshaderc=disabled", "-Dspirv-cross=disabled", "-Dvdpau=disabled", "-Dvaapi=disabled",
    "-Dcaca=disabled", "-Dsixel=disabled", "-Dxv=disabled", "-Dx11=disabled", "-Dx11-clipboard=disabled",
    "-Dwayland=disabled", "-Ddrm=disabled", "-Dgbm=disabled", "-Degl=disabled", "-Dgl=disabled", "-Dplain-gl=disabled",
    "-Dgl-cocoa=disabled", "-Dgl-x11=disabled", "-Dgl-win32=disabled", "-Degl-x11=disabled", "-Degl-wayland=disabled",
    "-Degl-drm=disabled", "-Degl-angle=disabled", "-Degl-android=disabled", "-Dalsa=disabled", "-Djack=disabled",
    "-Dpulse=disabled", "-Dpipewire=disabled", "-Dsdl2-audio=disabled", "-Dsdl2-video=disabled",
    "-Dsdl2-gamepad=disabled", "-Doss-audio=disabled", "-Dsndio=disabled", "-Dopenal=disabled",
    "-Daudiounit=disabled", "-Daudiotrack=disabled", "-Daaudio=disabled", "-Dopensles=disabled", "-Dwasapi=disabled",
    "-Dcoreaudio=enabled", "-Davfoundation=disabled", "-Dcocoa=disabled", "-Dmacos-touchbar=disabled",
    "-Dmacos-media-player=disabled", "-Dmacos-cocoa-cb=disabled", "-Dswift-build=disabled",
    "-Dvideotoolbox-gl=disabled", "-Dvideotoolbox-pl=disabled", "-Dios-gl=disabled", "-Dandroid-media-ndk=disabled",
    "-Dcuda-hwaccel=disabled", "-Dcuda-interop=disabled", "-Dd3d11=disabled", "-Ddirect3d=disabled",
    "-Dd3d-hwaccel=disabled", "-Dd3d9-hwaccel=disabled", "-Ddmabuf-wayland=disabled", "-Damf=disabled",
    "-Dmacos-10-15-4-features=disabled", "-Dmacos-11-features=enabled", "-Dmacos-11-3-features=enabled",
    "-Dmacos-12-features=enabled", "-Dhtml-build=disabled", "-Dmanpage-build=disabled", "-Dpdf-build=disabled",
]

FFMPEG_OPTIONS = [
    "--cc=clang", "--cxx=clang++", "--enable-shared", "--disable-static",
    "--disable-doc", "--disable-debug",
    "--disable-encoders", "--disable-muxers", "--disable-devices", "--disable-avdevice",
    "--enable-videotoolbox", "--enable-audiotoolbox",
    "--enable-openssl", "--enable-libxml2", "--enable-libaribb24", "--enable-libzvbi", "--enable-version3", "--enable-gpl",
    "--enable-libzimg", "--enable-libdav1d", "--disable-libass",
    "--disable-xlib", "--disable-libxcb", "--disable-sdl2", "--disable-alsa", "--disable-libdrm",
    "--disable-vaapi", "--disable-vdpau", "--disable-vulkan",
]


def floor():
    return FLOOR_FILE.read_text().strip()


def file_sha256(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fingerprint():
    payload = {"sources": SOURCES, "vendored": VENDORED, "floor": floor(), "script": file_sha256(Path(__file__))}
    return hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()


def run(command, cwd=None, env=None):
    print("+ " + " ".join(str(part) for part in command), flush=True)
    subprocess.run(command, cwd=cwd, env=env, check=True)


def stage_vendored(ctx, name, tree):
    entry = VENDORED[name]
    archive = download(entry, BUILD_ROOT / "downloads")
    staging = ctx["work"] / (name + "-vendored")
    shutil.rmtree(staging, ignore_errors=True)
    unpacked = extract(archive, staging)
    target = tree / entry["target"]
    shutil.rmtree(target, ignore_errors=True)
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(unpacked / entry["source"], target)


def download(source, directory):
    target = directory / source["filename"]
    if target.is_file() and file_sha256(target) == source["sha256"]:
        return target
    directory.mkdir(parents=True, exist_ok=True)
    partial = target.with_name(target.name + ".part")
    print(f"downloading {source['url']}", flush=True)
    with urllib.request.urlopen(source["url"], timeout=180) as response, partial.open("wb") as output:
        shutil.copyfileobj(response, output, 1 << 20)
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


def tool_env(prefix, target):
    flag = f"-mmacosx-version-min={target}"
    env = dict(os.environ)
    for name in ("CFLAGS", "CXXFLAGS"):
        env[name] = f"{env.get(name, '').strip()} {flag}".strip()
    env["CPPFLAGS"] = f"{env.get('CPPFLAGS', '').strip()} -I{prefix / 'include'}".strip()
    env["LDFLAGS"] = f"{env.get('LDFLAGS', '').strip()} {flag} -L{prefix / 'lib'}".strip()
    env["CC"] = "clang"
    env["CXX"] = "clang++"
    env["MACOSX_DEPLOYMENT_TARGET"] = target
    pkgconfig = str(prefix / "lib/pkgconfig")
    env["PKG_CONFIG_LIBDIR"] = pkgconfig
    env["PKG_CONFIG_PATH"] = pkgconfig
    brew = shutil.which("brew")
    if brew:
        homebrew = Path(subprocess.check_output([brew, "--prefix"], text=True).strip())
        aclocal = [homebrew / "share/aclocal", homebrew / "opt/gettext/share/aclocal"]
        env["ACLOCAL_PATH"] = os.pathsep.join(str(path) for path in aclocal if path.is_dir())
        gettext_bin = homebrew / "opt/gettext/bin"
        if gettext_bin.is_dir():
            env["PATH"] = os.pathsep.join([str(gettext_bin), env.get("PATH", "")])
    return env


def configure_build(ctx, source, options, env=None):
    env = env or ctx["env"]
    build = ctx["work"] / (source.name + "-build")
    build.mkdir(parents=True, exist_ok=True)
    run([str(source / "configure"), f"--prefix={ctx['prefix']}", f"--libdir={ctx['prefix'] / 'lib'}", *options],
        cwd=build, env=env)
    run(["make", f"-j{ctx['jobs']}"], cwd=build, env=env)
    run(["make", "install"], cwd=build, env=env)


def meson_build(ctx, source, options):
    build = ctx["work"] / (source.name + "-build")
    flag = f"-mmacosx-version-min={ctx['target']}"
    run([
        "meson", "setup", str(build), str(source), f"--prefix={ctx['prefix']}", *MESON_COMMON,
        f"-Dc_args={flag}", f"-Dc_link_args={flag}", f"-Dcpp_args={flag}", f"-Dcpp_link_args={flag}", *options,
    ], env=ctx["env"])
    run(["meson", "install", "-C", str(build)], env=ctx["env"])


def collect_licenses(ctx, name, source):
    licenses = ctx["prefix"] / "licenses"
    licenses.mkdir(parents=True, exist_ok=True)
    for path in sorted(source.rglob("*")):
        if not path.is_file():
            continue
        relative = path.relative_to(source)
        if len(relative.parts) > 3:
            continue
        if path.name.upper().startswith(("LICENSE", "LICENCE", "COPYING", "COPYRIGHT")) and path.stat().st_size < 600_000:
            target = licenses / f"{name}-{'_'.join(relative.parts)}"
            shutil.copy2(path, target)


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


def build_libass(ctx, source):
    configure_build(ctx, source, [
        "--enable-shared", "--disable-static", "--enable-coretext", "--disable-fontconfig",
        "--enable-libunibreak",
    ])


def system_zlib(ctx):
    sdk = Path(subprocess.check_output(["xcrun", "--show-sdk-path"], text=True).strip())
    header = sdk / "usr/include/zlib.h"
    version = re.search(r'#define\s+ZLIB_VERSION\s+"([^"]+)"', header.read_text()).group(1)
    pkgconfig = ctx["prefix"] / "lib/pkgconfig"
    pkgconfig.mkdir(parents=True, exist_ok=True)
    (pkgconfig / "zlib.pc").write_text(
        f"prefix={sdk}/usr\nlibdir=${{prefix}}/lib\nincludedir=${{prefix}}/include\n\n"
        f"Name: zlib\nDescription: macOS SDK zlib\nVersion: {version}\n"
        f"Libs: -L${{libdir}} -lz\nCflags: -I${{includedir}}\n"
    )


def build_libpng(ctx, source):
    system_zlib(ctx)
    configure_build(ctx, source, ["--enable-shared", "--disable-static"])
    pkgconfig = ctx["prefix"] / "lib/pkgconfig"
    alias = pkgconfig / "libpng.pc"
    if not alias.is_file() and (pkgconfig / "libpng16.pc").is_file():
        shutil.copy2(pkgconfig / "libpng16.pc", alias)


def build_libunibreak(ctx, source):
    configure_build(ctx, source, ["--enable-shared", "--disable-static"])


def build_aribb24(ctx, source):
    run(["sh", "bootstrap"], cwd=source, env=ctx["env"])
    configure_build(ctx, source, ["--enable-shared", "--disable-static"])


def build_uchardet(ctx, source):
    flag = f"-mmacosx-version-min={ctx['target']}"
    build = ctx["work"] / "uchardet-build"
    run([
        "cmake", "-S", str(source), "-B", str(build), f"-DCMAKE_INSTALL_PREFIX={ctx['prefix']}",
        "-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_INSTALL_LIBDIR=lib", "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
        f"-DCMAKE_INSTALL_NAME_DIR={ctx['prefix'] / 'lib'}",
        f"-DCMAKE_OSX_DEPLOYMENT_TARGET={ctx['target']}", f"-DCMAKE_C_FLAGS={flag}", f"-DCMAKE_CXX_FLAGS={flag}",
        f"-DCMAKE_SHARED_LINKER_FLAGS={flag}", "-DBUILD_BINARY=OFF", "-DBUILD_SHARED_LIBS=ON",
    ], env=ctx["env"])
    run(["cmake", "--build", str(build), "--parallel", ctx["jobs"]], env=ctx["env"])
    run(["cmake", "--install", str(build)], env=ctx["env"])


def build_openssl(ctx, source):
    run([
        "perl", str(source / "Configure"), "darwin64-arm64-cc", f"--prefix={ctx['prefix']}",
        "--libdir=lib", "--openssldir=/etc/ssl", "shared", "no-tests", "no-apps", "no-autoload-config",
    ], cwd=source, env=ctx["env"])
    run(["make", f"-j{ctx['jobs']}"], cwd=source, env=ctx["env"])
    run(["make", "install_sw"], cwd=source, env=ctx["env"])


def build_zimg(ctx, source):
    run(["sh", "autogen.sh"], cwd=source, env=ctx["env"])
    configure_build(ctx, source, [
        "--enable-shared", "--disable-static", "--disable-testapp", "--disable-example", "--disable-unit-test",
    ])


def build_dav1d(ctx, source):
    meson_build(ctx, source, [
        "-Denable_asm=true", "-Denable_tools=false", "-Denable_examples=false", "-Denable_tests=false",
        "-Denable_docs=false",
    ])


def build_zvbi(ctx, source):
    run(["sh", "autogen.sh"], cwd=source, env=ctx["env"])
    env = dict(ctx["env"])
    env["ac_cv_lib_png_png_destroy_write_struct"] = "no"
    configure_build(ctx, source, [
        "--enable-shared", "--disable-static", "--disable-v4l", "--disable-dvb", "--disable-bktr",
        "--disable-proxy", "--disable-tests", "--disable-examples", "--without-doxygen", "--without-x",
        "--disable-nls",
    ], env=env)


def build_libxml2(ctx, source):
    system_zlib(ctx)
    configure_build(ctx, source, [
        "--enable-shared", "--disable-static", "--without-python", "--without-lzma", "--without-iconv",
    ])
    pkgconfig = ctx["prefix"] / "lib/pkgconfig/libxml-2.0.pc"
    if pkgconfig.is_file():
        lines = ["Cflags: -I${includedir} -I${includedir}/libxml2" if line.startswith("Cflags:") else line
                 for line in pkgconfig.read_text().splitlines()]
        pkgconfig.write_text("\n".join(lines) + "\n")


def run_captured(command, log, cwd=None, env=None):
    print("+ " + " ".join(str(part) for part in command), flush=True)
    with Path(log).open("wb") as output:
        process = subprocess.Popen(command, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        for line in process.stdout:
            output.write(line)
            sys.stdout.buffer.write(line)
            sys.stdout.flush()
        code = process.wait()
    if code:
        raise subprocess.CalledProcessError(code, command)


def build_ffmpeg(ctx, source):
    flag = f"-mmacosx-version-min={ctx['target']}"
    build = ctx["work"] / "ffmpeg-build"
    build.mkdir(parents=True, exist_ok=True)
    run_captured([str(source / "configure"), f"--prefix={ctx['prefix']}", f"--extra-cflags={flag}",
                  f"--extra-ldflags={flag}", *FFMPEG_OPTIONS],
                 ctx["prefix"] / "ffmpeg-configure.txt", cwd=build, env=ctx["env"])
    run(["make", f"-j{ctx['jobs']}"], cwd=build, env=ctx["env"])
    run(["make", "install"], cwd=build, env=ctx["env"])


def build_libplacebo(ctx, source):
    for name in VENDORED:
        stage_vendored(ctx, name, source)
    meson_build(ctx, source, [
        "-Dvulkan=disabled", "-Dvk-proc-addr=disabled", "-Dopengl=disabled", "-Dgl-proc-addr=disabled",
        "-Dd3d11=disabled", "-Dglslang=disabled", "-Dshaderc=disabled", "-Dlcms=disabled", "-Ddovi=disabled",
        "-Dlibdovi=disabled", "-Ddemos=false", "-Dtests=false", "-Dbench=false", "-Dfuzz=false",
        "-Dunwind=disabled", "-Dxxhash=disabled",
    ])
    for directory in (source / "3rdparty/Vulkan-Headers/include").iterdir():
        target = ctx["prefix"] / "include" / directory.name
        shutil.rmtree(target, ignore_errors=True)
        shutil.copytree(directory, target)


def build_mpv(ctx, source):
    meson_build(ctx, source, MPV_OPTIONS)


BUILDERS = {
    "freetype": build_freetype,
    "fribidi": build_fribidi,
    "harfbuzz": build_harfbuzz,
    "libunibreak": build_libunibreak,
    "libpng": build_libpng,
    "libxml2": build_libxml2,
    "libass": build_libass,
    "aribb24": build_aribb24,
    "uchardet": build_uchardet,
    "zimg": build_zimg,
    "dav1d": build_dav1d,
    "zvbi": build_zvbi,
    "openssl": build_openssl,
    "ffmpeg": build_ffmpeg,
    "libplacebo": build_libplacebo,
    "mpv": build_mpv,
}


def ensure(force=False):
    key = fingerprint()
    prefix = BUILD_ROOT / "prefix"
    marker = BUILD_ROOT / "fingerprint"
    library = prefix / "lib/libmpv.2.dylib"
    if not force and marker.is_file() and marker.read_text().strip() == key and library.is_file():
        print(f"macOS mpv runtime: reusing {prefix}", flush=True)
        return prefix
    shutil.rmtree(prefix, ignore_errors=True)
    shutil.rmtree(BUILD_ROOT / "work", ignore_errors=True)
    prefix.mkdir(parents=True, exist_ok=True)
    target = floor()
    ctx = {
        "prefix": prefix, "work": BUILD_ROOT / "work", "target": target,
        "env": tool_env(prefix, target), "jobs": str(min(8, os.cpu_count() or 1)),
    }
    for source in SOURCES:
        archive = download(source, BUILD_ROOT / "downloads")
        work = ctx["work"] / source["name"]
        shutil.rmtree(work, ignore_errors=True)
        tree = extract(archive, work)
        print(f"building {source['name']} {source['version']} for macOS {target}", flush=True)
        BUILDERS[source["name"]](ctx, tree)
        collect_licenses(ctx, source["name"], tree)
    shutil.rmtree(ctx["work"], ignore_errors=True)
    marker.write_text(key + "\n")
    return prefix


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fingerprint", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--check-sources", action="store_true")
    args = parser.parse_args()
    if args.fingerprint:
        print(fingerprint())
        return
    if args.check_sources:
        for source in [*SOURCES, *VENDORED.values()]:
            download(source, BUILD_ROOT / "downloads")
            print(f"{source['filename']} {source['sha256'][:12]}")
        return
    print(ensure(force=args.force))


if __name__ == "__main__":
    main()
