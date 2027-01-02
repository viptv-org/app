# Desktop mpv runtime

The desktop app loads one libmpv per platform from the checksummed runtime in
`mpv-runtime/<os>-<arch>/`. `tools/build_mpv.py` hashes the manifest and every
file, unzips the runtime into the app's cache on first play and loads only that
copy. Each platform builds its own runtime from pinned upstream sources and
checksummed packages:

| Platform | Recipe | Extras |
|---|---|---|
| Windows x64 | `tools/build_mpv_windows.py` (MSYS2 UCRT64) | `tools/verify_mpv_windows_runtime.py`, `tools/check_windows_playback.py`, `tools/measure_windows_first_play.py` |
| macOS | `tools/build_mpv_macos.py` | `tools/check_macos_runtime_components.py`, `tools/check_macos_playback.py` |
| Linux x86-64 | `tools/build_linux_mpv_runtime.py` and `tools/linux-mpv/` | `tools/verify_linux_mpv_runtime.py` |

`tools/mpv_runtime_components.py` is the one list of decoders, demuxers,
protocols, filters, bitstream filters and hardware decoders every runtime must
keep; each platform's check runs `ffmpeg -decoders` and friends against it.

`app checks` uploads the Linux runtime as an artifact named after its recipe
(`build_linux_mpv_runtime.py --print-cache-key`). `app real-player` runs the
`@RealPlayerTest` classes on it and fails when `scripts/ci/shipped-mpv-runtime.py`
finds none.

## Linux

`tools/linux-mpv/mpv.patch` carries mpv's commit `1a78f9fa8e`, which starts
PipeWire's thread only once mpv is connected. Drop that part when the pinned mpv
contains it.

## Windows

`platform-builds.yml` runs `python3 tools/build_mpv_windows.py --fingerprint`
for the cache key and then builds the runtime when the key misses. The build
needs gcc, binutils, nasm, pkgconf, meson, ninja, cmake, autoconf, automake,
libtool, make and python from MSYS2 UCRT64. It reads only the pins in the script
and writes `build/mpv-windows/prefix`, `build/mpv-windows/runtime` and
`build/mpv-windows/tools` (`ffmpeg.exe`, `ffprobe.exe`, `mpv.exe`, never shipped).
Set `VIPTV_MPV_RUNTIME_DIR=build/mpv-windows/runtime` to package it locally.

The runtime is decode-only: FFmpeg is built without encoders, muxers, devices
and autodetected libraries, and mpv without scripts, disc, device, curl and
Vulkan/OpenGL/D3D11 render contexts. It keeps the hardware decoders (d3d11va,
dxva2, d3d12va, NVDEC/CUVID), libdav1d, libass with DirectWrite fonts, zimg,
libplacebo, libzvbi for teletext subtitles, SChannel TLS and the HLS/DASH
demuxers. Vulkan and D3D11 render contexts need shaderc and SPIRV-Cross and are
left for the GPU video path.
Nine inputs are fetched as checksummed MSYS2 packages instead of built: zlib,
winpthreads, libgcc, libstdc++, zimg (MSYS2's aclocal cannot regenerate its
autotools build inside a relocated installation), libdovi (for libplacebo's
Dolby Vision reshaping), libpng, the GNU gettext runtime and zvbi.
`tools/windows-mpv/mpv.patch` compiles mpv's D3D11 helpers with `d3d-hwaccel`
and settles the DXGI debug GUID with mingw-w64's `dxgidebug.h`.

`verify_mpv_windows_runtime.py` fails on encoder, OCR, speech, disc, GLib or
Vulkan DLLs, on a missing required library, on a DLL that belongs to no
component, on a manifest checksum or licence text mismatch, and over the budget
of 64 DLLs or 90 MiB unpacked. `verify_desktop.py` applies the same rules to the
DLLs inside the built jar.

`check_windows_playback.py` encodes synthetic H.264, HEVC 10-bit, AV1, AAC,
E-AC-3, styled ASS and PGS fixtures with ffmpeg (plus HLS and DASH), then plays
them from disk and over HTTP through the packaged app's own mpv smoke
(`VIPTV_MPV_SMOKE_MEDIA`, `VIPTV_MPV_SMOKE_REPORT`), and probes HLS over HTTPS
with the built `mpv.exe` to exercise SChannel. The smoke fails when any fixture
errors or produces no picture frame, after writing every report line. The update path is covered
by `measure_windows_first_play.py`: the runtime cache directory is named after
the manifest hash, so a new runtime never reuses the previously extracted files.

## macOS

`tools/build_mpv_macos.py` builds libmpv, FFmpeg and their dependency closure
from the pinned sources, including zvbi from its pinned source tarball with only
the teletext decoder: no V4L, DVB, proxy daemon, X11, PNG export or NLS. The
build needs Xcode command line tools plus meson, ninja, pkgconf, autoconf,
automake, libtool and gettext. Every source ships its licence text and the
packaged runtime check fails when a component lacks one.

`check_macos_playback.py` plays the local fixtures through the built mpv CLI and
the packaged app's own mpv smoke, including `tools/playback-fixtures/teletext.ts`
(black H.264 video with a DVB teletext subtitle page) to prove the teletext track
is selected as a subtitle and renders non-black pixels. `make_playback_fixtures.py`
regenerates both checked-in fixtures.
