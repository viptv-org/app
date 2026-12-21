#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

JOBS=${JOBS:-4}
OUT=${OUT:-/out}
CACHE=${CACHE:-/cache}
LICENSES=${LICENSES:-/licenses}
SRC=${SRC:-/opt/viptv-linux-mpv}
PREFIX=${PREFIX:-/opt/viptv}
PROBE_DIR=${PROBE_DIR:-}
source "$SRC/pins.env"

export PATH="$PREFIX/bin:$PATH"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}"
export CFLAGS="-O3 -march=x86-64 -mtune=generic -fPIC"
export CXXFLAGS="$CFLAGS"

work=$(mktemp -d /tmp/viptv-linux-mpv.XXXXXX)
trap 'rm -rf "$work"' EXIT
mkdir -p "$CACHE"

fetch() {
  local url=$1 sha=$2 name=$3
  local file="$CACHE/$name"
  if [ ! -f "$file" ] || ! printf '%s  %s\n' "$sha" "$file" | sha256sum -c --status; then
    curl -fsSL --retry 3 --retry-delay 2 -o "$file.part" "$url"
    printf '%s  %s\n' "$sha" "$file.part" | sha256sum -c --status
    mv "$file.part" "$file"
  fi
}

extract() {
  local name=$1 dest=$2
  mkdir -p "$dest"
  tar -xf "$CACHE/$name" -C "$dest" --strip-components=1
}

meson_build() {
  local name=$1 source=$2
  shift 2
  meson setup "$work/build-$name" "$source" --prefix="$PREFIX" --libdir=lib --buildtype=release \
    -Ddefault_library=shared -Db_lto=false "$@"
  ninja -C "$work/build-$name" -j "$JOBS"
  ninja -C "$work/build-$name" install
}

have() {
  [ -n "$(find "$PREFIX/lib" -maxdepth 1 -name "$1*.so*" -print -quit 2>/dev/null)" ]
}

fetch "$ZIMG_URL" "$ZIMG_SHA256" "zimg-$ZIMG_VERSION.tar.gz"
fetch "$DAV1D_URL" "$DAV1D_SHA256" "dav1d-$DAV1D_VERSION.tar.gz"
fetch "$LIBASS_URL" "$LIBASS_SHA256" "libass-$LIBASS_VERSION.tar.gz"
fetch "$LIBPLACEBO_URL" "$LIBPLACEBO_SHA256" "libplacebo-$LIBPLACEBO_VERSION.tar.gz"
fetch "$GLAD_URL" "$GLAD_SHA256" "glad-$GLAD_COMMIT.tar.gz"
fetch "$JINJA_URL" "$JINJA_SHA256" "jinja-$JINJA_COMMIT.tar.gz"
fetch "$MARKUPSAFE_URL" "$MARKUPSAFE_SHA256" "markupsafe-$MARKUPSAFE_COMMIT.tar.gz"
fetch "$FASTFLOAT_URL" "$FASTFLOAT_SHA256" "fast_float-$FASTFLOAT_COMMIT.tar.gz"
fetch "$VULKAN_HEADERS_URL" "$VULKAN_HEADERS_SHA256" "vulkan-headers-$VULKAN_HEADERS_COMMIT.tar.gz"
fetch "$FFMPEG_URL" "$FFMPEG_SHA256" "ffmpeg-$FFMPEG_VERSION.tar.xz"
fetch "$MPV_URL" "$MPV_SHA256" "mpv-$MPV_VERSION.tar.gz"

if ! have libzimg; then
  extract "zimg-$ZIMG_VERSION.tar.gz" "$work/zimg"
  (cd "$work/zimg" && ./autogen.sh && ./configure --prefix="$PREFIX" --libdir="$PREFIX/lib" \
    --disable-simd --disable-testapp --disable-example --disable-unit-test && make -j "$JOBS" && make install)
fi

if ! have libdav1d; then
  extract "dav1d-$DAV1D_VERSION.tar.gz" "$work/dav1d"
  meson_build dav1d "$work/dav1d" \
    -Denable_asm=false -Denable_tools=false -Denable_tests=false -Denable_docs=false
fi

if ! have libass; then
  extract "libass-$LIBASS_VERSION.tar.gz" "$work/libass"
  meson_build libass "$work/libass" \
    -Dasm=disabled -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled -Dcheckasm=disabled
fi

if ! have libplacebo; then
  extract "libplacebo-$LIBPLACEBO_VERSION.tar.gz" "$work/libplacebo"
  extract "glad-$GLAD_COMMIT.tar.gz" "$work/libplacebo/3rdparty/glad"
  extract "jinja-$JINJA_COMMIT.tar.gz" "$work/libplacebo/3rdparty/jinja"
  extract "markupsafe-$MARKUPSAFE_COMMIT.tar.gz" "$work/libplacebo/3rdparty/markupsafe"
  extract "fast_float-$FASTFLOAT_COMMIT.tar.gz" "$work/libplacebo/3rdparty/fast_float"
  extract "vulkan-headers-$VULKAN_HEADERS_COMMIT.tar.gz" "$work/libplacebo/3rdparty/Vulkan-Headers"
  meson_build libplacebo "$work/libplacebo" \
    -Dopengl=enabled -Dgl-proc-addr=enabled -Dvulkan=disabled -Dd3d11=disabled \
    -Dshaderc=disabled -Dglslang=disabled -Dlcms=disabled -Ddovi=disabled -Dlibdovi=disabled \
    -Ddemos=false -Dtests=false -Dunwind=disabled -Dxxhash=disabled
fi

if ! have libavcodec; then
  extract "ffmpeg-$FFMPEG_VERSION.tar.xz" "$work/ffmpeg"
  (cd "$work/ffmpeg" && ./configure \
    --prefix="$PREFIX" --libdir="$PREFIX/lib" \
    --enable-shared --disable-static --disable-programs --disable-doc --disable-debug \
    --disable-avdevice --disable-postproc --disable-encoders --disable-muxers --enable-gpl \
    --disable-autodetect --enable-zlib --enable-gnutls --enable-libdav1d --enable-libzimg \
    --enable-libdrm --enable-vaapi --enable-vdpau --enable-xlib --disable-x86asm \
    --disable-avx --disable-avx2 --disable-avx512 --disable-avx512icl --disable-fma3 --disable-fma4 \
    && make -j "$JOBS" && make install)
fi

if ! have libmpv; then
  extract "mpv-$MPV_VERSION.tar.gz" "$work/mpv"
  meson_build mpv "$work/mpv" \
    -Dcplayer=false -Dlibmpv=true -Dgpl=true -Dbuild-date=false -Dtests=false -Dfuzzers=false \
    -Dhtml-build=disabled -Dmanpage-build=disabled -Dpdf-build=disabled \
    -Dcdda=disabled -Dcplugins=disabled -Ddvbin=disabled -Ddvdnav=disabled -Diconv=disabled \
    -Djavascript=disabled -Djpeg=disabled -Dlcms2=disabled -Dlibarchive=disabled \
    -Dlibavdevice=disabled -Dlibbluray=disabled -Dlua=disabled -Dpthread-debug=disabled \
    -Drubberband=disabled -Dsdl2-gamepad=disabled -Duchardet=disabled -Duwp=disabled \
    -Dvapoursynth=disabled -Dvector=disabled -Dwin32-threads=disabled -Dx11-clipboard=disabled \
    -Dzimg=enabled -Dzlib=enabled \
    -Dalsa=enabled -Daudiounit=disabled -Dcoreaudio=disabled -Davfoundation=disabled \
    -Djack=disabled -Dopenal=disabled -Daudiotrack=disabled -Daaudio=disabled -Dopensles=disabled \
    -Doss-audio=disabled -Dpipewire=disabled -Dpulse=disabled -Dsdl2-audio=disabled \
    -Dsndio=disabled -Dwasapi=disabled \
    -Dcaca=disabled -Dcocoa=disabled -Dd3d11=disabled -Ddirect3d=disabled \
    -Ddmabuf-wayland=disabled -Ddrm=disabled -Degl=disabled -Degl-android=disabled \
    -Degl-angle=disabled -Degl-angle-lib=disabled -Degl-angle-win32=disabled -Degl-drm=disabled \
    -Degl-wayland=disabled -Degl-x11=disabled -Dgbm=disabled -Dgl=enabled -Dgl-cocoa=disabled \
    -Dgl-dxinterop=disabled -Dgl-win32=disabled -Dgl-x11=disabled -Dsdl2-video=disabled \
    -Dshaderc=disabled -Dsixel=disabled -Dspirv-cross=disabled -Dplain-gl=enabled \
    -Dvdpau=disabled -Dvdpau-gl-x11=disabled -Dvaapi=disabled -Dvaapi-drm=disabled \
    -Dvaapi-wayland=disabled -Dvaapi-win32=disabled -Dvaapi-x11=disabled -Dvulkan=disabled \
    -Dwayland=disabled -Dx11=disabled -Dxv=disabled \
    -Dandroid-media-ndk=disabled -Dcuda-hwaccel=disabled -Dcuda-interop=disabled \
    -Dd3d-hwaccel=disabled -Dd3d9-hwaccel=disabled -Dgl-dxinterop-d3d9=disabled -Dios-gl=disabled \
    -Dvideotoolbox-gl=disabled -Dvideotoolbox-pl=disabled
fi

if [ -n "$PROBE_DIR" ]; then
  mkdir -p "$PROBE_DIR"
  gcc -O2 -march=x86-64 -mtune=generic -Wall -Wextra -I"$PREFIX/include" \
    "$SRC/probe.c" -o "$PROBE_DIR/smoke-probe" -ldl
fi

stage="$work/stage"
mkdir -p "$stage"
cp -L "$PREFIX/lib/libmpv.so.2" "$stage/libmpv.so.2"

host_lib='^(linux-vdso.*|ld-linux.*|lib(c|m|mvec|pthread|dl|rt|resolv|util|nsl|anl|BrokenLocale|crypt|nss_[^.]+|stdc\+\+|gcc_s)\.so.*|lib(asound|dbus-1|gnutls|systemd|pulse|pipewire-0\.3|jack|sdl2|udev|GL|EGL|GLX|GLESv[12]|GLESv1_CM|OpenGL|GLdispatch|vulkan|drm|gbm|va|va-drm|va-x11|va-wayland|vdpau|X11|Xau|Xdmcp|Xext|Xpresent|Xrandr|Xss|Xv|Xfixes|Xi|Xrender|Xtst|Xcursor|xcb[^.]*|xkbcommon)\.so.*)$'

resolve() {
  local name=$1 path
  if [ -e "$PREFIX/lib/$name" ]; then printf '%s\n' "$PREFIX/lib/$name"; return 0; fi
  path=$(ldconfig -p | awk -v n="$name" '$1 == n { print $NF; exit }')
  if [ -n "$path" ] && [ -e "$path" ]; then printf '%s\n' "$path"; return 0; fi
  return 1
}

queue=(libmpv.so.2)
while [ "${#queue[@]}" -gt 0 ]; do
  current=${queue[0]}
  queue=("${queue[@]:1}")
  while IFS= read -r needed; do
    [ -n "$needed" ] || continue
    if [[ $needed =~ $host_lib ]]; then continue; fi
    [ -e "$stage/$needed" ] && continue
    path=$(resolve "$needed") || { echo "unresolved mpv dependency $needed" >&2; exit 1; }
    cp -L "$path" "$stage/$needed"
    queue+=("$needed")
  done < <(patchelf --print-needed "$stage/$current")
done

for file in "$stage"/*.so*; do
  name=$(basename "$file")
  patchelf --set-soname "$name" "$file"
  patchelf --set-rpath '$ORIGIN' "$file"
  strip --strip-unneeded "$file"
done

while IFS= read -r file; do
  name=$(basename "$file")
  if [[ $name =~ $host_lib ]]; then
    echo "refusing to bundle host library $name" >&2
    exit 1
  fi
done < <(find "$stage" -type f -name '*.so*')

if LD_LIBRARY_PATH="$stage" ldd "$stage/libmpv.so.2" | grep -q 'not found'; then
  LD_LIBRARY_PATH="$stage" ldd "$stage/libmpv.so.2"
  exit 1
fi

cp "$LICENSES"/LICENSE* "$LICENSES"/NOTICE.txt "$stage/"

python3 - "$stage" "$PREFIX" <<'PY'
import hashlib, json, sys
from pathlib import Path
stage, prefix = Path(sys.argv[1]), Path(sys.argv[2])
def sha(path):
    digest = hashlib.sha256()
    with path.open('rb') as source:
        for chunk in iter(lambda: source.read(1 << 20), b''):
            digest.update(chunk)
    return digest.hexdigest()
files = {path.name: sha(path) for path in sorted(stage.iterdir()) if path.is_file()}
manifest = {
    'library': 'libmpv.so.2',
    'abi_major': 2,
    'platform': 'linux-x86-64',
    'origin': 'Debian bullseye glibc 2.31 x86-64 baseline source build of mpv, FFmpeg, libass, zimg, libplacebo and dav1d; host glibc, graphics, VAAPI/VDPAU and ALSA libraries',
    'upstream': 'https://github.com/mpv-player/mpv',
    'glibc_floor': '2.31',
    'isa_baseline': 'x86-64',
    'source_versions': [
        'mpv 0.41.0', 'FFmpeg 7.1.6', 'libass 0.17.5', 'zimg 3.0.6',
        'libplacebo 7.351.0', 'dav1d 1.5.1', 'Debian bullseye (glibc 2.31, gcc 10.2)',
    ],
    'files': files,
}
(stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(f'Assembled {manifest["library"]}: {len(files)} files for {manifest["platform"]}')
PY

mkdir -p "$OUT"
cp -L "$stage"/* "$OUT/"
