"""Play the local fixtures through a macOS mpv runtime and assert real decode."""
from pathlib import Path
import argparse
import http.server
import os
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading

import macos_packaged_runtime

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "tools/linux-mpv/fixtures"
EXTRA = ROOT / "tools/playback-fixtures"
PREFIX = ROOT / "build/mpv-macos/prefix"
PACKAGING_INPUT = ROOT / "composeApp/build/mpvResources/mpv-runtime/darwin-aarch64"

STATUS = "VIPTV {pos=${time-pos}} {hw=${hwdec-current}} {sub=[${sub-text}]} {codec=${current-tracks/sub/codec}} {gamma=${video-params/gamma}}"
LINE = re.compile(r"VIPTV \{pos=(?P<pos>\S+)\} \{hw=(?P<hw>\S*)\} \{sub=\[(?P<sub>.*?)\]\} \{codec=(?P<codec>\S*)\} \{gamma=(?P<gamma>\S*)\}")

LOADED = re.compile(r"dyld\[\d+\]: (?:<[^>]+> )?(/\S+\.dylib)")
# The mpv CLI links the engine objects directly; only the packaged app loads libmpv.2.dylib.
CLI_UNLINKED = {"libmpv.2.dylib"}
SMOKE_FIELD = re.compile(r"^([a-z]+)=(.*)$")

TONE_MAP = "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=mobius:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"

CASES = (
    {"name": "hls-h264-aac-tls13", "serve": "hls.m3u8", "length": 3, "min_position": 1.5},
    {"name": "dash-h264-aac", "path": "dash.mpd", "length": 3, "min_position": 1.5},
    {"name": "mkv-hevc-eac3-pgs", "path": "hevc-eac3-pgs.mkv", "extra_dir": True, "length": 3,
     "min_position": 1.5, "extra": ["--aid=1", "--sid=1"], "codec": "hdmv_pgs_subtitle"},
    {"name": "mpegts-h264-dvb-teletext", "path": "teletext.ts", "extra_dir": True, "length": 2,
     "min_position": 1.2, "extra": ["--sid=1"], "codec": "dvb_teletext"},
    {"name": "mp4-h264-polish-cp1250", "path": "h264-aac.mp4", "length": 3, "min_position": 1.5,
     "extra": ["--sub-file={fixtures}/polish-cp1250.srt"], "subtitle": "Za\u017c\u00f3\u0142\u0107"},
    {"name": "mp4-h264-cyrillic-cp1251", "path": "h264-aac.mp4", "length": 3, "min_position": 1.5,
     "extra": ["--sub-file={fixtures}/cyrillic-cp1251.srt"], "subtitle": "\u041f\u0440\u0438\u0432\u0435\u0442"},
    {"name": "mkv-av1", "path": "av1.mkv", "length": 2, "min_position": 0.8},
    {"name": "mkv-hdr10-tonemap", "path": "hevc10-pq.mkv", "length": 2, "min_position": 0.8,
     "extra": ["--vf={tone_map}"], "gamma": "pq"},
)


def certificate(directory):
    key, cert, config = directory / "key.pem", directory / "cert.pem", directory / "openssl.cnf"
    config.write_text(
        "[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n"
        "[dn]\nCN=127.0.0.1\n"
        "[ext]\nsubjectAltName=IP:127.0.0.1\nbasicConstraints=critical,CA:TRUE\n"
    )
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2",
                    "-keyout", str(key), "-out", str(cert), "-config", str(config)],
                   check=True, capture_output=True)
    return key, cert


NEGOTIATED = []


def serve(root, key, cert):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.maximum_version = ssl.TLSVersion.TLSv1_3
    context.load_cert_chain(cert, key)

    class Handler(http.server.SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=str(root), **kwargs)

        def log_message(self, *args):
            pass

        def end_headers(self):
            NEGOTIATED.append(self.connection.version())
            super().end_headers()

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, server.server_address[1]


def play(mpv, url, env, length, extra=(), timeout=120):
    command = [str(mpv), "--no-config", "--vo=null", "--ao=null", f"--length={length}",
               f"--term-status-msg={STATUS}", "--hwdec=auto-safe", *extra, url]
    process = subprocess.run(command, capture_output=True, text=True, timeout=timeout, env=env)
    output = process.stdout + process.stderr
    position, hwdec, subtitle, codec, gamma = 0.0, "no", "", "", ""
    for match in LINE.finditer(output.replace("\r", "\n")):
        try:
            position = max(position, parse_time(match.group("pos")))
        except ValueError:
            pass
        if match.group("hw") not in ("", "no"):
            hwdec = match.group("hw")
        subtitle = match.group("sub") if match.group("sub") else subtitle
        codec = match.group("codec") if match.group("codec") not in ("", "(unavailable)") else codec
        gamma = match.group("gamma") if match.group("gamma") not in ("", "(unavailable)") else gamma
    return {"returncode": process.returncode, "position": position, "hwdec": hwdec, "subtitle": subtitle,
            "codec": codec, "gamma": gamma, "output": output}


def runtime_env(runtime, trust=None, print_libraries=False):
    env = {key: value for key, value in os.environ.items() if key not in ("SSL_CERT_FILE", "SSL_CERT_DIR")}
    if runtime is not None:
        env["DYLD_LIBRARY_PATH"] = str(Path(runtime).resolve())
        if print_libraries:
            env["DYLD_PRINT_LIBRARIES"] = "1"
    if trust is not None:
        env["SSL_CERT_FILE"] = str(trust)
    return env


def loaded_libraries(output):
    return [match.group(1) for match in LOADED.finditer(output)]


def parse_smoke_report(text):
    entries = {}
    for line in text.splitlines():
        fields = {}
        for part in line.split("\t"):
            match = SMOKE_FIELD.match(part)
            if match:
                fields[match.group(1)] = match.group(2)
        if fields.get("media"):
            entries[fields["media"]] = fields
    return entries


def run_packaged_smoke(app, work):
    launcher = macos_packaged_runtime.bundle(app) / "Contents/MacOS/VIPTV"
    if not launcher.is_file():
        return [f"packaged launcher not found: {launcher}"]
    media = EXTRA / "teletext.ts"
    result, report = work / "smoke-result.txt", work / "smoke-report.txt"
    environment = {key: value for key, value in os.environ.items() if not key.startswith("DYLD_")}
    environment["VIPTV_MPV_SMOKE_TEST"] = str(result)
    environment["VIPTV_MPV_SMOKE_REPORT"] = str(report)
    environment["VIPTV_MPV_SMOKE_MEDIA"] = str(media)
    process = subprocess.run([str(launcher)], capture_output=True, text=True, timeout=180, env=environment)
    if process.returncode != 0 or not result.is_file() or result.read_text().strip() != "verified-mpv-runtime":
        tail = " | ".join((process.stdout + process.stderr).splitlines()[-6:])
        return [f"packaged mpv smoke exited {process.returncode}: {tail}"]
    entries = parse_smoke_report(report.read_text(encoding="utf-8", errors="replace") if report.is_file() else "")
    entry = entries.get(str(media))
    print(f"packaged-teletext-smoke: {entry}")
    if entry is None:
        return ["packaged mpv smoke wrote no teletext report line"]
    problems = []
    if entry.get("error"):
        problems.append(f"teletext playback failed: {entry['error']}")
    if entry.get("picture") != "true" or int(entry.get("frames", "0")) < 2:
        problems.append(f"teletext produced no rendered picture (frames={entry.get('frames')}, picture={entry.get('picture')})")
    if "dvb_teletext" not in entry.get("subcodec", ""):
        problems.append(f"teletext track codec is {entry.get('subcodec')!r}")
    if "h264" not in entry.get("vcodec", ""):
        problems.append(f"video codec is {entry.get('vcodec')!r}")
    return problems


def run_case(mpv, runtime, case, base, trust):
    url = (f"https://127.0.0.1:{base}/{case['serve']}" if case.get("serve")
           else str((EXTRA if case.get("extra_dir") else FIXTURES) / case["path"]))
    extra = [option.format(fixtures=FIXTURES, tone_map=TONE_MAP) for option in case.get("extra", [])]
    result = play(mpv, url, runtime_env(runtime, trust=trust, print_libraries=True), case["length"], extra)
    return {"case": case, **result, "loaded": loaded_libraries(result["output"])}


def parse_time(value):
    parts = value.split(":")
    seconds = 0.0
    for part in parts:
        seconds = seconds * 60 + float(part)
    return seconds


def check(result):
    case, problems = result["case"], []
    if result["returncode"] != 0:
        problems.append(f"mpv exited {result['returncode']}")
    if result["position"] < case["min_position"]:
        problems.append(f"position {result['position']:.2f}s < {case['min_position']}s")
    errors = [line for line in result["output"].splitlines() if re.search(r"\berror:", line)]
    if errors:
        problems.append(f"mpv reported {errors[:2]}")
    if problems:
        tail = [line for line in result["output"].splitlines() if line.strip()][-6:]
        problems.append("output: " + " | ".join(tail))
    if case.get("subtitle") and case["subtitle"] not in result["subtitle"]:
        problems.append(f"subtitle {result['subtitle']!r} lacks {case['subtitle']!r}")
    if case.get("codec") and case["codec"] not in result["codec"]:
        problems.append(f"subtitle codec {result['codec']!r} lacks {case['codec']!r}")
    if case.get("gamma") and result["gamma"] != case["gamma"]:
        problems.append(f"gamma {result['gamma']!r} != {case['gamma']!r}")
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mpv", type=Path, default=PREFIX / "bin/mpv")
    parser.add_argument("--packaging-input", type=Path, default=PACKAGING_INPUT)
    parser.add_argument("--app", type=Path)
    parser.add_argument("--fixtures", type=Path, default=FIXTURES)
    args = parser.parse_args()
    if not args.mpv.is_file():
        raise SystemExit(f"mpv not found: {args.mpv}")
    work = Path(tempfile.mkdtemp(prefix="viptv-playback-"))
    runtime, bundled, expected = None, [], []
    failures = []
    if args.app:
        runtime, manifest = macos_packaged_runtime.extract(args.app, work, packaging_input=args.packaging_input)
        bundled = sorted(path.name for path in runtime.glob("*.dylib"))
        expected = [name for name in bundled if name not in CLI_UNLINKED]
        print(f"extracted the packaged runtime from the app jar: {len(manifest['files'])} files equal to the packaging input, "
              f"{len(bundled)} dylibs")
        for problem in macos_packaged_runtime.licence_problems(manifest, runtime):
            failures.append(("runtime-licences", problem))
            print(f"runtime-licences: {problem}")
    key, trust = certificate(work)
    server, port = serve(args.fixtures, key, trust)
    try:
        for case in CASES:
            result = run_case(args.mpv, runtime, case, port, trust)
            problems = check(result)
            loaded = {Path(path).resolve(): path for path in result["loaded"]}
            if runtime is not None:
                resolved = runtime.resolve()
                expected = [name for name in bundled if name not in CLI_UNLINKED]
                missing = [name for name in expected if (resolved / name) not in loaded]
                if missing:
                    problems.append(f"runtime libraries not loaded from the packaged copy: {missing}")
            failures += [(case["name"], problem) for problem in problems]
            count = sum(1 for path in loaded if runtime is not None and Path(path).is_relative_to(runtime.resolve()))
            print(f"{case['name']}: position={result['position']:.2f}s hwdec={result['hwdec']} "
                  f"subtitle={result['subtitle'][:40]!r} codec={result['codec']} gamma={result['gamma']} "
                  f"{count} packaged libs {'ok' if not problems else 'FAIL'}")
            for problem in problems:
                print(f"  {problem}")
        if runtime is not None:
            print(f"mpv loaded {len(expected)} packaged runtime libraries from the extracted copy "
                  f"({', '.join(sorted(CLI_UNLINKED))} is loaded by the packaged app smoke)")
            for problem in run_packaged_smoke(args.app, work):
                failures.append(("packaged-app-teletext", problem))
                print(f"  {problem}")
    finally:
        server.shutdown()
        shutil.rmtree(work, ignore_errors=True)
    versions = sorted(set(NEGOTIATED))
    if any(case.get("serve") for case in CASES):
        print(f"TLS versions served: {', '.join(versions) or 'none'}")
        if versions != ["TLSv1.3"]:
            failures.append(("tls", f"served {versions}, expected TLSv1.3 only"))
    if failures:
        print(f"FAIL: {len(failures)} playback problems")
        return 1
    print("PASS: HLS over TLS 1.3, DASH, HEVC/E-AC-3/PGS, DVB teletext, cp1250 and cp1251 subtitles, AV1 and the HDR tone map played")
    return 0


if __name__ == "__main__":
    sys.exit(main())
