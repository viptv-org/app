"""Make fixtures with ffmpeg on this machine and play them through the packaged Windows app.

The app runs its own libmpv render context, so a picture here means the bundled
runtime decoded, rendered and drew subtitles, not that a system player could.
"""
from pathlib import Path
import argparse
import http.server
import json
import os
import re
import shutil
import socketserver
import ssl
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))

import make_playback_fixtures

STYLED_ASS = """[Script Info]
ScriptType: v4.00+
PlayResX: 320
PlayResY: 180

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,28,&H000000FF,&H0000FFFF,&H00000000,&H80000000,-1,0,0,0,100,100,0,0,1,2,0,2,10,10,16,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:00:10.00,Default,,0,0,0,,{\\pos(160,90)\\b1\\c&H0000FF&}VIPTV ASS
"""

CASES = (
    {"name": "h264-aac", "media": "h264-aac.mp4", "vcodec": "h264", "acodec": "aac", "hardware": True},
    {"name": "hevc10-aac", "media": "hevc10.mp4", "vcodec": "hevc", "acodec": "aac", "hardware": True},
    {"name": "av1-aac", "media": "av1.mkv", "vcodec": "av1", "acodec": "aac", "hardware": True},
    {"name": "eac3", "media": "eac3.mkv", "vcodec": "h264", "acodec": "eac3"},
    {"name": "styled-ass", "media": "black-ass.mkv", "vcodec": "h264", "subcodec": "ass", "subtitle": "VIPTV ASS"},
    {"name": "pgs-subtitle", "media": "pgs.mkv", "vcodec": "h264", "subcodec": "hdmv_pgs_subtitle"},
    {"name": "dvb-teletext", "media": "teletext.ts", "vcodec": "h264", "subcodec": "dvb_teletext"},
    {"name": "hls-over-http", "serve": "hls/index.m3u8", "vcodec": "h264", "acodec": "aac"},
    {"name": "dash-over-http", "serve": "dash/index.mpd", "vcodec": "h264", "acodec": "aac"},
)

LINE = re.compile(r"^(?P<key>[a-z]+)=(?P<value>.*)$")


def run(command, cwd=None):
    print("+ " + " ".join(str(part) for part in command), flush=True)
    process = subprocess.run([str(part) for part in command], cwd=cwd, capture_output=True, text=True)
    if process.returncode:
        print(process.stdout)
        print(process.stderr)
        raise SystemExit(f"{command[0]} exited {process.returncode}")


def encode(ffmpeg, directory, name, *arguments):
    run([ffmpeg, "-hide_banner", "-nostdin", "-y", "-loglevel", "error", *arguments, name], cwd=directory)


def video_and_sine(duration=3, size="320x180", rate=24):
    return ["-f", "lavfi", "-i", f"testsrc2=size={size}:rate={rate}:duration={duration}",
            "-f", "lavfi", "-i", f"sine=frequency=440:duration={duration}:sample_rate=48000"]


def make_fixtures(ffmpeg, directory):
    common = video_and_sine()
    encode(ffmpeg, directory, "h264-aac.mp4", *common,
           "-map", "0:v", "-map", "1:a", "-c:v", "libx264", "-profile:v", "high", "-pix_fmt", "yuv420p",
           "-c:a", "aac", "-b:a", "96k", "-shortest")
    encode(ffmpeg, directory, "hevc10.mp4", *common,
           "-map", "0:v", "-map", "1:a", "-c:v", "libx265", "-pix_fmt", "yuv420p10le",
           "-x265-params", "log-level=error", "-c:a", "aac", "-b:a", "96k", "-shortest")
    av1 = ["libsvtav1", "-preset", "10", "-crf", "45"]
    try:
        encode(ffmpeg, directory, "av1.mkv", *common, "-map", "0:v", "-map", "1:a", "-c:v", *av1,
               "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k", "-shortest")
    except SystemExit:
        encode(ffmpeg, directory, "av1.mkv", *common, "-map", "0:v", "-map", "1:a",
               "-c:v", "libaom-av1", "-cpu-used", "8", "-crf", "45", "-pix_fmt", "yuv420p",
               "-c:a", "aac", "-b:a", "96k", "-shortest")
    encode(ffmpeg, directory, "eac3.mkv", *common,
           "-map", "0:v", "-map", "1:a", "-c:v", "libx264", "-pix_fmt", "yuv420p",
           "-c:a", "eac3", "-ac", "6", "-b:a", "384k", "-shortest")
    (directory / "styled.ass").write_text(STYLED_ASS, encoding="utf-8")
    encode(ffmpeg, directory, "black-ass.mkv",
           "-f", "lavfi", "-i", "color=c=black:size=320x180:rate=24:duration=3",
           "-i", "styled.ass",
           "-map", "0:v", "-map", "1:s", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:s", "copy",
           "-disposition:s:0", "default", "-t", "3")
    (directory / "captions.sup").write_bytes(make_playback_fixtures.pgs(320, 180))
    encode(ffmpeg, directory, "pgs.mkv",
           "-f", "lavfi", "-i", "color=c=black:size=320x180:rate=24:duration=3",
           "-f", "sup", "-i", "captions.sup",
           "-map", "0:v", "-map", "1:s", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:s", "copy",
           "-disposition:s:0", "default", "-t", "3")
    make_playback_fixtures.teletext(ffmpeg, directory)
    (directory / "hls").mkdir(exist_ok=True)
    run([ffmpeg, "-hide_banner", "-nostdin", "-y", "-loglevel", "error", "-i", "h264-aac.mp4",
         "-c", "copy", "-f", "hls", "-hls_time", "1", "-hls_playlist_type", "vod",
         "-hls_segment_filename", "hls/segment%d.ts", "hls/index.m3u8"], cwd=directory)
    (directory / "dash").mkdir(exist_ok=True)
    run([ffmpeg, "-hide_banner", "-nostdin", "-y", "-loglevel", "error", "-i", "h264-aac.mp4",
         "-c", "copy", "-f", "dash", "-seg_duration", "1", "-use_template", "1", "-use_timeline", "0",
         "dash/index.mpd"], cwd=directory)


def serve(directory, key=None, cert=None):
    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(directory), **kwargs)

        def log_message(self, *args):
            pass

    socketserver.TCPServer.allow_reuse_address = True
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    if key and cert:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(str(cert), str(key))
        server.socket = context.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, server.server_address[1]


def certificate(directory):
    key, cert, config = directory / "key.pem", directory / "cert.pem", directory / "openssl.cnf"
    config.write_text(
        "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n"
        "[dn]\nCN=127.0.0.1\n"
        "[ext]\nsubjectAltName=IP:127.0.0.1\nbasicConstraints=critical,CA:TRUE\n"
    )
    run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2",
         "-keyout", key.name, "-out", cert.name, "-config", config.name], cwd=directory)
    return key, cert


def tls_probe(mpv, runtime, port, work):
    if not mpv:
        return True, "no built mpv to probe TLS with"
    environment = dict(os.environ)
    environment["PATH"] = str(Path(runtime or ".").resolve()) + os.pathsep + environment.get("PATH", "")
    url = f"https://127.0.0.1:{port}/hls/index.m3u8"
    process = subprocess.run(
        [str(mpv), "--no-config", "--terminal=yes", "--vo=null", "--ao=null", "--tls-verify=no", "--frames=10",
         "--length=2", "--term-status-msg=${current-tracks/video/codec}|${current-tracks/audio/codec}", url],
        capture_output=True, timeout=120, env=environment)
    output = (process.stdout + process.stderr).decode("utf-8", errors="replace")
    tail = " ".join(line.strip() for line in output.splitlines() if line.strip())[-400:]
    ok = process.returncode == 0 and "h264|aac" in output and "Failed to recognize" not in output
    return ok, tail


def hardware_device(ffmpeg):
    if not ffmpeg or not Path(ffmpeg).is_file():
        return False, "no ffmpeg to probe with"
    probe = subprocess.run(
        [str(ffmpeg), "-hide_banner", "-nostdin", "-init_hw_device", "d3d11va=d3d",
         "-f", "lavfi", "-i", "nullsrc=s=256x144:d=0.1", "-frames:v", "1", "-f", "null", "-"],
        capture_output=True, text=True)
    output = (probe.stdout + probe.stderr).strip().splitlines()
    return probe.returncode == 0, " | ".join(output[-2:])


def app_run(app, media, report, cache):
    launcher = Path(app) / "VIPTV.exe"
    if not launcher.is_file():
        launcher = Path(app) / "VIPTV" / "VIPTV.exe"
    if not launcher.is_file():
        raise SystemExit(f"packaged launcher not found under {app}")
    result = Path(cache).parent / "result.txt"
    environment = dict(os.environ)
    environment["LOCALAPPDATA"] = str(cache)
    environment["VIPTV_MPV_SMOKE_TEST"] = str(result)
    environment["VIPTV_MPV_SMOKE_REPORT"] = str(report)
    environment["VIPTV_MPV_SMOKE_MEDIA"] = ";".join(media)
    result.unlink(missing_ok=True)
    Path(report).unlink(missing_ok=True)
    stdout, stderr = Path(cache).parent / "stdout.txt", Path(cache).parent / "stderr.txt"
    started = time.monotonic()
    with stdout.open("wb") as out, stderr.open("wb") as err:
        process = subprocess.Popen([str(launcher)], env=environment, stdout=out, stderr=err)
        try:
            code = process.wait(timeout=180)
        except subprocess.TimeoutExpired:
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)], capture_output=True)
            code = None
    elapsed = time.monotonic() - started
    if code != 0 or not result.is_file() or result.read_text().strip() != "verified-mpv-runtime":
        print(f"launcher exit code {code} after {elapsed:.1f}s")
        for path in (stdout, stderr, report):
            if path.is_file():
                print(f"--- {path.name}")
                print(path.read_text(errors="replace")[-4000:])
        raise SystemExit(f"packaged {launcher} did not complete the mpv smoke")
    return elapsed


def diagnose(mpv, runtime, media):
    if not mpv:
        return
    environment = dict(os.environ)
    environment["PATH"] = str(Path(runtime or ".").resolve()) + os.pathsep + environment.get("PATH", "")
    process = subprocess.run(
        [str(mpv), "--no-config", "--vo=null", "--ao=null", "--length=2", "--msg-level=all=v", media],
        capture_output=True, timeout=120, env=environment)
    output = (process.stdout + process.stderr).decode("utf-8", errors="replace")
    tail = [line for line in output.splitlines() if line.strip()][-20:]
    print(f"--- mpv diagnostics for {media}")
    print("\n".join(tail))


def parse(report):
    entries = {}
    for line in Path(report).read_text(encoding="utf-8", errors="replace").splitlines():
        fields = {}
        for part in line.split("\t"):
            match = LINE.match(part)
            if match:
                fields[match.group("key")] = match.group("value")
        if fields.get("media"):
            entries[fields["media"]] = fields
    return entries


def check(case, entry, notes):
    problems = []
    if entry is None:
        return [f"{case['name']}: no playback report"]
    if entry.get("error"):
        return [f"{case['name']}: {entry['error']}"]
    if entry.get("picture") != "true" or int(entry.get("frames", "0")) < 2:
        problems.append(f"{case['name']}: no rendered picture (frames={entry.get('frames')})")
    if int(entry.get("width", "0")) <= 0:
        problems.append(f"{case['name']}: no video size")
    for field, key in (("vcodec", "vcodec"), ("acodec", "acodec")):
        if case.get(field) and case[field] not in entry.get(key, ""):
            problems.append(f"{case['name']}: {field} is {entry.get(key)!r}, expected {case[field]}")
    if case.get("subcodec") and case["subcodec"] not in entry.get("subcodec", ""):
        problems.append(f"{case['name']}: subtitle codec is {entry.get('subcodec')!r}, expected {case['subcodec']}")
    if case.get("subtitle") and case["subtitle"] not in entry.get("sub", ""):
        problems.append(f"{case['name']}: subtitle text is {entry.get('sub')!r}, expected {case['subtitle']}")
    if case.get("hardware"):
        decoder = entry.get("hwdec", "no")
        if decoder in ("no", ""):
            notes.append(f"{case['name']}: software decode")
        elif not decoder.startswith(("d3d11va", "dxva2", "d3d12va")):
            problems.append(f"{case['name']}: hwdec-current is {decoder!r}, expected d3d11va")
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", type=Path, required=True, help="Packaged app image directory")
    parser.add_argument("--ffmpeg", default=shutil.which("ffmpeg"), help="ffmpeg used only to make fixtures")
    parser.add_argument("--media", type=Path, help="Reuse fixtures from this directory instead of making them")
    parser.add_argument("--mpv", type=Path, help="Built mpv.exe, used to explain a failing fixture")
    parser.add_argument("--runtime", type=Path, help="Runtime directory the built mpv.exe needs on PATH")
    parser.add_argument("--json-out", type=Path)
    parser.add_argument("--keep", action="store_true")
    args = parser.parse_args()
    if not args.ffmpeg:
        raise SystemExit("ffmpeg with encoders is required to make the fixtures")
    work = Path(args.media or tempfile.mkdtemp(prefix="viptv-windows-media-"))
    work.mkdir(parents=True, exist_ok=True)
    if args.media is None or not (work / "dash/index.mpd").is_file() or not (work / "teletext.ts").is_file():
        make_fixtures(args.ffmpeg, work)
    hardware, hardware_detail = hardware_device(args.ffmpeg)
    print(f"D3D11 video device: {'present' if hardware else 'absent'} ({hardware_detail})")
    key, cert = certificate(work)
    server, port = serve(work)
    tls_server, tls_port = serve(work, key, cert)
    try:
        media, expected = [], {}
        for case in CASES:
            url = (f"http://127.0.0.1:{port}/{case['serve']}" if case.get("serve")
                   else str(work / case["media"]))
            media.append(url)
            expected[url] = case
        cache = Path(tempfile.mkdtemp(prefix="viptv-windows-cache-")) / "VIPTV"
        report = cache.parent / "report.txt"
        elapsed = app_run(args.app, media, report, cache)
        entries = parse(report)
        problems, notes, rows = [], [], []
        for url, case in expected.items():
            case_problems = check(case, entries.get(url), notes)
            problems += case_problems
            entry = entries.get(url, {})
            rows.append({"case": case["name"], "host": case.get("serve") and "http" or "disk",
                         "vcodec": entry.get("vcodec"), "acodec": entry.get("acodec"),
                         "hwdec": entry.get("hwdec"), "subcodec": entry.get("subcodec") or "",
                         "sub": (entry.get("sub") or "")[:24], "frames": entry.get("frames"),
                         "ms": entry.get("ms")})
            print(f"{case['name']}: {rows[-1]['host']} vcodec={rows[-1]['vcodec']} acodec={rows[-1]['acodec']} "
                  f"hwdec={rows[-1]['hwdec']} sub={rows[-1]['subcodec'] or '-'} frames={rows[-1]['frames']} "
                  f"{'ok' if not case_problems else 'FAIL'}")
        print(f"packaged app played {len(rows)} fixtures in {elapsed:.1f}s")
        tls_ok, tls_detail = tls_probe(args.mpv, args.runtime, tls_port, work)
        print(f"TLS over SChannel (HLS over https): {'ok' if tls_ok else 'FAIL'} {tls_detail if not tls_ok else ''}")
        if not tls_ok:
            problems.append(f"TLS over SChannel failed: {tls_detail}")
        if args.json_out:
            args.json_out.parent.mkdir(parents=True, exist_ok=True)
            args.json_out.write_text(json.dumps(
                {"hardware_decode_available": hardware, "hardware_probe": hardware_detail,
                 "app_seconds": round(elapsed, 2), "fixtures": rows, "notes": notes, "problems": problems},
                indent=2) + "\n")
        if notes:
            print("notes: " + "; ".join(notes))
        if problems:
            for problem in problems:
                print(f"FAIL {problem}")
            for url, case in expected.items():
                if any(problem.startswith(case["name"]) for problem in problems):
                    diagnose(args.mpv, args.runtime, url)
            raise SystemExit(f"{len(problems)} playback problems")
        print("PASS: H.264, HEVC 10-bit, AV1, AAC, E-AC-3, styled ASS and PGS played from disk and over HTTP")
    finally:
        server.shutdown()
        tls_server.shutdown()
        if not args.keep:
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
