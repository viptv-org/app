"""Play the local fixtures through a macOS mpv runtime and assert real decode."""
from pathlib import Path
import argparse
import hashlib
import http.server
import json
import os
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
import zipfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "tools/linux-mpv/fixtures"
EXTRA = ROOT / "tools/playback-fixtures"
PREFIX = ROOT / "build/mpv-macos/prefix"

STATUS = "VIPTV {pos=${time-pos}} {hw=${hwdec-current}} {sub=[${sub-text}]} {codec=${current-tracks/sub/codec}} {gamma=${video-params/gamma}}"
LINE = re.compile(r"VIPTV \{pos=(?P<pos>\S+)\} \{hw=(?P<hw>\S*)\} \{sub=\[(?P<sub>.*?)\]\} \{codec=(?P<codec>\S*)\} \{gamma=(?P<gamma>\S*)\}")

TONE_MAP = "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=mobius:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"

CASES = (
    {"name": "hls-h264-aac-tls13", "serve": "hls.m3u8", "length": 3, "min_position": 1.5},
    {"name": "dash-h264-aac", "path": "dash.mpd", "length": 3, "min_position": 1.5},
    {"name": "mkv-hevc-eac3-pgs", "path": "hevc-eac3-pgs.mkv", "extra_dir": True, "length": 3,
     "min_position": 1.5, "extra": ["--aid=1", "--sid=1"], "codec": "hdmv_pgs_subtitle"},
    {"name": "mp4-h264-polish-cp1250", "path": "h264-aac.mp4", "length": 3, "min_position": 1.5,
     "extra": ["--sub-file={fixtures}/polish-cp1250.srt"], "subtitle": "Za\u017c\u00f3\u0142\u0107"},
    {"name": "mp4-h264-cyrillic-cp1251", "path": "h264-aac.mp4", "length": 3, "min_position": 1.5,
     "extra": ["--sub-file={fixtures}/cyrillic-cp1251.srt"], "subtitle": "\u041f\u0440\u0438\u0432\u0435\u0442"},
    {"name": "mkv-av1", "path": "av1.mkv", "length": 2, "min_position": 0.8},
    {"name": "mkv-hdr10-tonemap", "path": "hevc10-pq.mkv", "length": 2, "min_position": 0.8,
     "extra": ["--vf={tone_map}"], "gamma": "pq"},
)


def sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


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


def run_case(mpv, runtime, case, base, trust):
    command = [str(mpv), "--no-config", "--vo=null", "--ao=null",
               f"--length={case['length']}", f"--term-status-msg={STATUS}", "--hwdec=auto-safe"]
    command += [option.format(fixtures=FIXTURES, tone_map=TONE_MAP) for option in case.get("extra", [])]
    if case.get("serve"):
        command.append(f"https://127.0.0.1:{base}/{case['serve']}")
    else:
        directory = EXTRA if case.get("extra_dir") else FIXTURES
        command.append(str(directory / case["path"]))
    env = dict(os.environ, SSL_CERT_FILE=str(trust), LD_LIBRARY_PATH=str(Path(runtime) / "lib"))
    process = subprocess.run(command, capture_output=True, text=True, timeout=120, env=env)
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
    return {"case": case, "returncode": process.returncode, "position": position, "hwdec": hwdec,
            "subtitle": subtitle, "codec": codec, "gamma": gamma, "output": output}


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


def verify_packaged_bytes(app, runtime):
    if app.suffix != ".app":
        bundles = sorted(path for path in app.glob("*.app") if path.is_dir())
        assert len(bundles) == 1, f"Expected one app bundle in {app}, found {len(bundles)}"
        app = bundles[0]
    jars = list(Path(app).rglob("composeApp-desktop-*.jar"))
    assert len(jars) == 1, f"Expected one app jar, found {len(jars)}"
    prefix = "mpv-runtime/darwin-aarch64/"
    with zipfile.ZipFile(jars[0]) as archive:
        entries = {name[len(prefix):] for name in archive.namelist()
                   if name.startswith(prefix) and not name.endswith("/")}
        manifest = json.loads(archive.read(prefix + "manifest.json"))
        expected = set(manifest["files"]) | {"manifest.json"}
        assert entries == expected, (sorted(entries - expected), sorted(expected - entries))
        for name, digest in manifest["files"].items():
            packaged = hashlib.sha256(archive.read(prefix + name)).hexdigest()
            assert packaged == digest, f"Packaged {name} differs from the runtime build"
    print(f"packaged runtime bytes match the build input ({len(manifest['files'])} files)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mpv", type=Path, default=PREFIX / "bin/mpv")
    parser.add_argument("--runtime", type=Path, default=PREFIX)
    parser.add_argument("--app", type=Path)
    parser.add_argument("--fixtures", type=Path, default=FIXTURES)
    args = parser.parse_args()
    if not args.mpv.is_file():
        raise SystemExit(f"mpv not found: {args.mpv}")
    if args.app:
        verify_packaged_bytes(args.app, args.runtime)
    work = Path(tempfile.mkdtemp(prefix="viptv-playback-"))
    key, trust = certificate(work)
    server, port = serve(args.fixtures, key, trust)
    failures = []
    try:
        for case in CASES:
            result = run_case(args.mpv, args.runtime, case, port, trust)
            problems = check(result)
            failures += [(case["name"], problem) for problem in problems]
            print(f"{case['name']}: position={result['position']:.2f}s hwdec={result['hwdec']} "
                  f"subtitle={result['subtitle'][:40]!r} codec={result['codec']} gamma={result['gamma']} "
                  f"{'ok' if not problems else 'FAIL'}")
            for problem in problems:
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
    print("PASS: HLS over TLS 1.3, DASH, HEVC/E-AC-3/PGS, cp1250 and cp1251 subtitles, AV1 and the HDR tone map played")
    return 0


if __name__ == "__main__":
    sys.exit(main())
