#!/usr/bin/env python3
"""Play the fixtures with the portable Linux mpv runtime on hosts unlike the build machine.

Every distribution starts without audio, VAAPI, VDPAU or X11 libraries. The audio scenarios add a
sound server with a null sink and no ALSA plugin. The baseline scenario emulates a CPU without AVX.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
import threading

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_linux_mpv_runtime import ROOT, docker_command

FIXTURES = ROOT / "tools/linux-mpv/fixtures"
APT = "export DEBIAN_FRONTEND=noninteractive; apt-get update -qq; apt-get install -y -qq --no-install-recommends"
BARE = """
if ldconfig -p | grep -E 'lib(asound|pulse|pipewire-|va|vdpau|drm|X11|jack|sndio)[.-]'; then echo 'the host is not bare' >&2; exit 1; fi
"""

PLAY = """
$PROBE play /runtime h264-aac.mp4
$PROBE play /runtime hevc10-pq.mkv
$PROBE play /runtime av1.mkv
$PROBE play /runtime hevc10-pq.mkv vf=tone-map
"""
SUBTITLES = """
export LC_ALL=C.UTF-8
EXPECT_SUBTITLE='Привет, это проверка кодировки субтитров в плеере' $PROBE subtitle /runtime h264-aac.mp4 sub-files=cyrillic-cp1251.srt
EXPECT_SUBTITLE='Zażółć gęślą jaźń' $PROBE subtitle /runtime h264-aac.mp4 sub-files=polish-cp1250.srt
"""
NETWORK = """
$PROBE play /runtime $SERVER/h264-aac.mp4 tls-verify=yes tls-ca-file=/tls/cert.pem
if $PROBE play /runtime $SERVER/h264-aac.mp4 tls-verify=yes 2>/dev/null; then echo 'an untrusted certificate was accepted' >&2; exit 1; fi
$PROBE play /runtime $SERVER/hls.m3u8
$PROBE play /runtime $SERVER/dash.mpd
"""
PULSE = """
rm -f /usr/lib/x86_64-linux-gnu/alsa-lib/libasound_module_*
pulseaudio -n -D --exit-idle-time=-1 -L module-native-protocol-unix -L module-null-sink
EXPECT_AO=pulse $PROBE audio /runtime h264-aac.mp4
"""
PIPEWIRE = """
rm -f /usr/lib/x86_64-linux-gnu/alsa-lib/libasound_module_*
export XDG_RUNTIME_DIR=/run/user/0
mkdir -p -m 700 $XDG_RUNTIME_DIR /etc/pipewire/pipewire.conf.d /run/systemd/seats /run/systemd/sessions /run/systemd/users /run/systemd/machines
cat > /etc/pipewire/pipewire.conf.d/null-sink.conf <<'CONF'
context.objects = [ { factory = adapter args = {
  factory.name = support.null-audio-sink node.name = null-sink media.class = Audio/Sink
  audio.position = [ FL FR ] object.linger = true } } ]
CONF
export DBUS_SESSION_BUS_ADDRESS=$(dbus-daemon --session --fork --print-address)
pipewire & sleep 1
wireplumber & sleep 3
EXPECT_AO=pipewire $PROBE audio /runtime h264-aac.mp4
"""
COEXIST = """
$PROBE coexist /runtime libgtk-3.so.0 libgtk-4.so.1 libgio-2.0.so.0 libpango-1.0.so.0 libsecret-1.so.0 \\
  libfontconfig.so.1 libfreetype.so.6 libharfbuzz.so.0 libcurl.so.4 libsystemd.so.0 libdbus-1.so.3 \\
  libpulse.so.0 libpipewire-0.3.so.0 libGL.so.1 libGLX_mesa.so.0 libEGL_mesa.so.0 libgbm.so.1 libva.so.2 libvdpau.so.1 \\
  $(ls /usr/lib64/dri/*_drv_video.so /usr/lib64/libgallium*.so /usr/lib64/libvulkan_*.so /usr/lib64/gio/modules/*.so)
"""
BASELINE_CPU = """
PROBE="qemu-x86_64 -cpu qemu64 /probe/smoke-probe"
code=0; $PROBE avx2 || code=$?
[ $code -eq 132 ] || { echo "the emulated CPU executed AVX2 (exit $code)" >&2; exit 1; }
""" + PLAY + SUBTITLES

SCENARIOS = {
    "ubuntu 22.04": ("ubuntu:22.04", f"{APT} libgnutls30", BARE + PLAY + SUBTITLES + NETWORK),
    "debian 12": ("debian:12", f"{APT} libgnutls30", BARE + PLAY + SUBTITLES + NETWORK),
    "fedora 42": ("fedora:42", "dnf install -y -q gnutls libstdc++ glibc-gconv-extra", BARE + PLAY + SUBTITLES + NETWORK),
    "pulseaudio": ("ubuntu:22.04", f"{APT} libgnutls30 pulseaudio", PULSE),
    "pipewire": ("debian:12", f"{APT} libgnutls30 pipewire wireplumber dbus", PIPEWIRE),
    "host libraries": ("fedora:42", "dnf install -y -q gnutls gtk3 gtk4 libsecret glib-networking libcurl pulseaudio-libs "
                       "pipewire-libs mesa-libGL mesa-libEGL mesa-libgbm mesa-dri-drivers mesa-va-drivers mesa-vulkan-drivers "
                       "libva libvdpau", COEXIST),
    "baseline cpu": ("debian:12", f"{APT} libgnutls30 qemu-user", BASELINE_CPU),
}


@contextmanager
def fixture_server(directory: Path):
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=localhost",
                    "-addext", "subjectAltName=DNS:localhost", "-keyout", directory / "key.pem",
                    "-out", directory / "cert.pem"], check=True, capture_output=True)
    handler = type("Handler", (SimpleHTTPRequestHandler,), {"log_message": lambda *_: None})
    server = type("Server", (ThreadingHTTPServer,), {"handle_error": lambda *_: None})(("127.0.0.1", 0), partial(handler, directory=str(FIXTURES)))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(directory / "cert.pem", directory / "key.pem")
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield f"https://localhost:{server.server_port}"
    finally:
        server.shutdown()


def run(base: list, name: str, mounts: list, server: str) -> tuple:
    image, install, checks = SCENARIOS[name]
    script = f"set -e\n( {install} ) >/tmp/install.log 2>&1 || {{ cat /tmp/install.log; exit 1; }}\n" \
             f"cd /fixtures\nPROBE=/probe/smoke-probe\n{checks}"
    command = base + ["run", "--rm", "--network", "host", "-e", f"SERVER={server}", *mounts, image, "bash", "-c", script]
    result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=900)
    return name, result.returncode, result.stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--scenario", action="append", choices=SCENARIOS)
    args = parser.parse_args()
    base = docker_command()
    failed = []
    with tempfile.TemporaryDirectory(prefix="viptv-mpv-tls-") as directory, \
            fixture_server(Path(directory)) as server, ThreadPoolExecutor(3) as pool:
        mounts = ["-v", f"{args.runtime.resolve()}:/runtime:ro", "-v", f"{FIXTURES}:/fixtures:ro",
                  "-v", f"{args.probe.resolve()}:/probe/smoke-probe:ro",
                  "-v", f"{directory}/cert.pem:/tls/cert.pem:ro"]
        for name, code, output in pool.map(lambda item: run(base, item, mounts, server), args.scenario or SCENARIOS):
            print(f"== {name}: {'passed' if code == 0 else f'failed (exit {code})'}\n{output}", flush=True)
            if code:
                failed.append(name)
    if failed:
        raise SystemExit(f"mpv runtime failed in: {', '.join(failed)}")


if __name__ == "__main__":
    main()
