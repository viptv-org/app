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
export LD_LIBRARY_PATH="$PREFIX/lib"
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
fetch "$LIBUNIBREAK_URL" "$LIBUNIBREAK_SHA256" "libunibreak-$LIBUNIBREAK_VERSION.tar.gz"
fetch "$LIBXML2_URL" "$LIBXML2_SHA256" "libxml2-$LIBXML2_VERSION.tar.xz"
fetch "$NV_CODEC_HEADERS_URL" "$NV_CODEC_HEADERS_SHA256" "nv-codec-headers-$NV_CODEC_HEADERS_VERSION.tar.gz"
fetch "$PIPEWIRE_URL" "$PIPEWIRE_SHA256" "pipewire-$PIPEWIRE_VERSION.tar.gz"
fetch "$HARFBUZZ_URL" "$HARFBUZZ_SHA256" "harfbuzz-$HARFBUZZ_VERSION.tar.xz"
fetch "$PATCHELF_URL" "$PATCHELF_SHA256" "patchelf-$PATCHELF_VERSION.tar.gz"
fetch "$MPV_URL" "$MPV_SHA256" "mpv-$MPV_VERSION.tar.gz"

mkdir -p "$work/host" "$PREFIX/lib/pkgconfig" "$PREFIX/include"
python3 "$SRC/host_libraries.py" "$SRC/host-libraries.txt" "$work/host"
cp "$work/host/viptv-host.h" "$PREFIX/include/"
gcc $CFLAGS -fvisibility=hidden -Wall -Werror -shared -Wl,-z,defs -Wl,-soname,libviptv-host.so.1 \
  "$work/host/loader.c" "$work/host/stubs.S" -o "$PREFIX/lib/libviptv-host.so.1" -ldl -lpthread
ln -sf libviptv-host.so.1 "$PREFIX/lib/libviptv-host.so"
host_cflags="-include $PREFIX/include/viptv-host.h"
host_ldflags="-L$PREFIX/lib -Wl,--no-as-needed -lviptv-host -Wl,--as-needed"

if [ ! -d "$PREFIX/include/ffnvcodec" ]; then
  extract "nv-codec-headers-$NV_CODEC_HEADERS_VERSION.tar.gz" "$work/nv-codec-headers"
  make -C "$work/nv-codec-headers" PREFIX="$PREFIX" install
fi

if [ ! -d "$PREFIX/include/vulkan" ]; then
  extract "vulkan-headers-$VULKAN_HEADERS_COMMIT.tar.gz" "$work/vulkan"
  cp -r "$work/vulkan/include/." "$PREFIX/include/"
fi

if [ ! -f "$PREFIX/lib/pkgconfig/libpipewire-0.3.pc" ]; then
  extract "pipewire-$PIPEWIRE_VERSION.tar.gz" "$work/pipewire"
  mkdir -p "$PREFIX/include/pipewire-0.3"
  cp -r "$work/pipewire/src/pipewire" "$work/pipewire/spa/include/spa" "$PREFIX/include/pipewire-0.3/"
  sed -e "s/@PIPEWIRE_API_VERSION@/0.3/; s/@PIPEWIRE_VERSION_MAJOR@/0/; s/@PIPEWIRE_VERSION_MINOR@/3/" \
    -e "s/@PIPEWIRE_VERSION_MICRO@/${PIPEWIRE_VERSION##*.}/" \
    "$work/pipewire/src/pipewire/version.h.in" > "$PREFIX/include/pipewire-0.3/pipewire/version.h"
  printf 'Name: libpipewire\nDescription: headers only\nVersion: %s\nCflags: -I%s\n' \
    "$PIPEWIRE_VERSION" "$PREFIX/include/pipewire-0.3" > "$PREFIX/lib/pkgconfig/libpipewire-0.3.pc"
fi

printf 'Name: sndio\nDescription: sndio\nVersion: 1.9.0\nLibs: -lsndio\n' > "$PREFIX/lib/pkgconfig/sndio.pc"

if [ ! -x "$PREFIX/bin/patchelf" ]; then
  extract "patchelf-$PATCHELF_VERSION.tar.gz" "$work/patchelf"
  (cd "$work/patchelf" && CXXFLAGS=-O2 ./configure --prefix="$PREFIX" && make -C src -j "$JOBS" install)
fi

if ! have libunibreak; then
  extract "libunibreak-$LIBUNIBREAK_VERSION.tar.gz" "$work/libunibreak"
  (cd "$work/libunibreak" && ./configure --prefix="$PREFIX" --libdir="$PREFIX/lib" --disable-static \
    && make -j "$JOBS" && make install)
fi

if ! have libxml2; then
  extract "libxml2-$LIBXML2_VERSION.tar.xz" "$work/libxml2"
  (cd "$work/libxml2" && ./configure --prefix="$PREFIX" --libdir="$PREFIX/lib" --disable-static \
    --without-python --without-icu --without-lzma --without-zlib --without-http --without-catalog --without-debug \
    && make -j "$JOBS" libxml2.la && make install-libLTLIBRARIES install-data \
    && install -m644 libxml-2.0.pc "$PREFIX/lib/pkgconfig/")
fi

if ! have libzimg; then
  extract "zimg-$ZIMG_VERSION.tar.gz" "$work/zimg"
  (cd "$work/zimg" && ./autogen.sh && ./configure --prefix="$PREFIX" --libdir="$PREFIX/lib" \
    --enable-simd --disable-testapp --disable-example --disable-unit-test && make -j "$JOBS" && make install)
fi

if ! have libdav1d; then
  extract "dav1d-$DAV1D_VERSION.tar.gz" "$work/dav1d"
  meson_build dav1d "$work/dav1d" \
    -Denable_asm=true -Denable_tools=false -Denable_tests=false -Denable_docs=false
fi

if ! have libharfbuzz; then
  extract "harfbuzz-$HARFBUZZ_VERSION.tar.xz" "$work/harfbuzz"
  meson_build harfbuzz "$work/harfbuzz" \
    -Dfreetype=enabled -Dgraphite2=enabled -Dglib=disabled -Dgobject=disabled -Dcairo=disabled -Dchafa=disabled \
    -Dicu=disabled -Dintrospection=disabled -Dtests=disabled -Ddocs=disabled -Dutilities=disabled
fi

if ! have libass; then
  extract "libass-$LIBASS_VERSION.tar.gz" "$work/libass"
  meson_build libass "$work/libass" \
    -Dasm=enabled -Dlibunibreak=enabled -Dfontconfig=enabled -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled -Dcheckasm=disabled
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
    -Dshaderc=disabled -Dglslang=disabled -Dlcms=disabled -Ddovi=enabled -Dlibdovi=disabled \
    -Ddemos=false -Dtests=false -Dunwind=disabled -Dxxhash=disabled
fi

if ! have libavcodec; then
  extract "ffmpeg-$FFMPEG_VERSION.tar.xz" "$work/ffmpeg"
  patch -d "$work/ffmpeg" -p1 < "$SRC/ffmpeg.patch"
  (cd "$work/ffmpeg" && ./configure \
    --prefix="$PREFIX" --libdir="$PREFIX/lib" \
    --extra-cflags="-march=x86-64 -mtune=generic -I$PREFIX/include $host_cflags" \
    --extra-ldflags="$host_ldflags" --extra-ldsoflags="-Wl,-z,defs" \
    --enable-shared --disable-static --disable-programs --disable-doc --disable-debug \
    --disable-avdevice --disable-encoders --disable-muxers --enable-gpl \
    --disable-autodetect --enable-zlib --enable-bzlib --enable-lzma --enable-iconv --enable-gnutls \
    --enable-libdav1d --enable-libzimg --enable-libxml2 --enable-libzvbi \
    --enable-libdrm --enable-vaapi --enable-vdpau --enable-xlib --enable-vulkan \
    --enable-ffnvcodec --enable-nvdec --enable-cuvid \
    && make -j "$JOBS" && make install)
fi

if ! have libmpv; then
  extract "mpv-$MPV_VERSION.tar.gz" "$work/mpv"
  patch -d "$work/mpv" -p1 < "$SRC/mpv.patch"
  CFLAGS="$CFLAGS $host_cflags" LDFLAGS="$host_ldflags" meson_build mpv "$work/mpv" \
    -Dcplayer=false -Dlibmpv=true -Dgpl=true -Dbuild-date=false -Dtests=false -Dfuzzers=false \
    -Dhtml-build=disabled -Dmanpage-build=disabled -Dpdf-build=disabled \
    -Dcdda=disabled -Dcplugins=disabled -Ddvbin=disabled -Ddvdnav=disabled -Diconv=enabled \
    -Djavascript=disabled -Djpeg=disabled -Dlcms2=disabled -Dlibarchive=disabled \
    -Dlibavdevice=disabled -Dlibbluray=disabled -Dlua=disabled -Dpthread-debug=disabled \
    -Drubberband=disabled -Dsdl2-gamepad=disabled -Duchardet=enabled -Duwp=disabled \
    -Dvapoursynth=disabled -Dvector=disabled -Dwin32-threads=disabled -Dx11-clipboard=disabled \
    -Dzimg=enabled -Dzlib=enabled \
    -Dalsa=enabled -Daudiounit=disabled -Dcoreaudio=disabled -Davfoundation=disabled \
    -Djack=enabled -Dopenal=disabled -Daudiotrack=disabled -Daaudio=disabled -Dopensles=disabled \
    -Doss-audio=disabled -Dpipewire=enabled -Dpulse=enabled -Dsdl2-audio=disabled \
    -Dsndio=enabled -Dwasapi=disabled \
    -Dcaca=disabled -Dcocoa=disabled -Dd3d11=disabled -Ddirect3d=disabled \
    -Ddmabuf-wayland=disabled -Ddrm=disabled -Degl=disabled -Degl-android=disabled \
    -Degl-angle=disabled -Degl-angle-lib=disabled -Degl-angle-win32=disabled -Degl-drm=disabled \
    -Degl-wayland=disabled -Degl-x11=disabled -Dgbm=disabled -Dgl=enabled -Dgl-cocoa=disabled \
    -Dgl-dxinterop=disabled -Dgl-win32=disabled -Dgl-x11=disabled -Dsdl2-video=disabled \
    -Dshaderc=disabled -Dsixel=disabled -Dspirv-cross=disabled -Dplain-gl=enabled \
    -Dvdpau=disabled -Dvdpau-gl-x11=disabled -Dvaapi=disabled -Dvaapi-drm=disabled \
    -Dvaapi-wayland=disabled -Dvaapi-win32=disabled -Dvaapi-x11=disabled -Dvulkan=disabled \
    -Dwayland=disabled -Dx11=disabled -Dxv=disabled \
    -Dandroid-media-ndk=disabled -Dcuda-hwaccel=enabled -Dcuda-interop=enabled \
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

host_lib='^(ld-linux-x86-64|libc|libm|libpthread|libdl|librt|libresolv|libstdc\+\+|libgcc_s|libgnutls)\.so.*$'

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

used=$(for file in "$stage"/*.so*; do nm -D --undefined-only "$file"; done | awk '{ print $NF }' | sed -n 's/^viptv_host_//p' | sort -u)
listed=$( { echo load; grep '^ ' "$SRC/host-libraries.txt" | tr -s ' ' '\n'; } | sed '/^$/d' | sort -u)
if [ "$used" != "$listed" ]; then
  echo 'host-libraries.txt differs from the symbols the runtime uses:' >&2
  diff <(echo "$listed") <(echo "$used") >&2 || true
  exit 1
fi

renames=()
for file in "$stage"/*.so*; do
  name=$(basename "$file")
  case $name in
    libmpv.so.2|libviptv-*) ;;
    *) renames+=(--replace-needed "$name" "libviptv-${name#lib}") ;;
  esac
done
for file in "$stage"/*.so*; do
  name=$(basename "$file")
  strip --strip-unneeded "$file"
  patchelf "${renames[@]}" "$file"
  patchelf --set-rpath '$ORIGIN' "$file"
  case $name in
    libmpv.so.2|libviptv-*) ;;
    *) patchelf --set-soname "libviptv-${name#lib}" "$file"
       mv "$file" "$stage/libviptv-${name#lib}" ;;
  esac
done

linked=$(LD_LIBRARY_PATH="$stage" ldd "$stage/libmpv.so.2") || { echo "$linked" >&2; exit 1; }
if grep -q 'not found' <<< "$linked"; then
  echo "$linked" >&2
  exit 1
fi

cp "$LICENSES"/LICENSE* "$LICENSES"/NOTICE.txt "$stage/"

versions=()
for name in MPV FFMPEG LIBASS HARFBUZZ ZIMG LIBPLACEBO DAV1D LIBUNIBREAK LIBXML2; do
  variable=${name}_VERSION
  versions+=("${name,,} ${!variable}")
done
python3 - "$stage" "$PREFIX" "${versions[@]}" 'Debian bullseye' <<'PY'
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
    'origin': 'Debian bullseye glibc 2.31 x86-64 baseline source build; host libc, C++ runtime and GnuTLS; audio servers, ALSA, VAAPI, VDPAU, DRM and X11 loaded from the host on demand',
    'upstream': 'https://github.com/mpv-player/mpv',
    'glibc_floor': '2.31',
    'isa_baseline': 'x86-64',
    'source_versions': sys.argv[3:],
    'files': files,
}
(stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
print(f'Assembled {manifest["library"]}: {len(files)} files for {manifest["platform"]}')
PY

mkdir -p "$OUT"
cp -L "$stage"/* "$OUT/"
