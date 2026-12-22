"""Prove the packaged macOS runtime trusts the system roots and refuses a self-signed server."""
from pathlib import Path
import argparse
import ctypes
import re
import shutil
import sys
import tempfile
import time

import check_macos_playback as playback
import macos_packaged_runtime

ROOT = Path(__file__).resolve().parents[1]
PREFIX = ROOT / "build/mpv-macos/prefix"
PACKAGING_INPUT = ROOT / "composeApp/build/mpvResources/mpv-runtime/darwin-aarch64"
FIXTURE_COMMIT = "037e5790a7b86ccf6a59c88cfe86d282c1786aea"
REMOTE = f"https://raw.githubusercontent.com/viptv-org/app/{FIXTURE_COMMIT}/tools/linux-mpv/fixtures/h264-aac.mp4"
CERTIFICATE = re.compile(r"certificate|unable to verify|self[- ]signed|SSL peer|CERT", re.IGNORECASE)
NETWORK = re.compile(r"connection|resolve|timed out|timeout|HTTP error|Server returned|Network is unreachable|Temporary failure|Could not resolve", re.IGNORECASE)
SYSTEM_CERT_FILE = "/etc/ssl/cert.pem"


def default_cert_file(runtime):
    runtime = Path(runtime)
    library_path = runtime / "libcrypto.3.dylib"
    if not library_path.is_file():
        library_path = runtime / "lib" / "libcrypto.3.dylib"
    library = ctypes.CDLL(str(library_path))
    library.X509_get_default_cert_file.restype = ctypes.c_char_p
    value = library.X509_get_default_cert_file()
    return value.decode() if value else None


def check_default_certificate_file(runtime):
    value = default_cert_file(runtime)
    exists = Path(value).is_file() if value else False
    print(f"(a) packaged libcrypto X509_get_default_cert_file() = {value} exists={exists}")
    if value != SYSTEM_CERT_FILE or not exists:
        print(f"FAIL: expected {SYSTEM_CERT_FILE} to exist; OpenSSL would trust no system roots")
        return 1
    return 0


def check_remote(mpv, runtime):
    env = playback.runtime_env(runtime)
    for attempt in range(1, 4):
        result = playback.play(mpv, REMOTE, env, length=3)
        if result["position"] >= 1.5 and result["returncode"] == 0:
            print(f"(b) played the public HTTPS fixture for {result['position']:.2f}s (attempt {attempt})")
            return 0
        output = result["output"]
        if CERTIFICATE.search(output):
            print("(b) FAIL: certificate verification rejected the public HTTPS fixture")
            print("    " + " | ".join([line for line in output.splitlines() if line.strip()][-4:]))
            return 1
        print(f"(b) attempt {attempt}: network error, retrying: " + " | ".join(
            [line for line in output.splitlines() if line.strip()][-3:]))
        if attempt < 3 and not NETWORK.search(output):
            break
        time.sleep(5)
    return 1


def check_self_signed(mpv, runtime, work):
    key, cert = playback.certificate(work)
    server, port = playback.serve(playback.FIXTURES, key, cert)
    try:
        result = playback.play(mpv, f"https://127.0.0.1:{port}/hls.m3u8", playback.runtime_env(runtime), length=2)
    finally:
        server.shutdown()
    matched = [line for line in result["output"].splitlines() if CERTIFICATE.search(line)]
    if result["position"] < 0.5 and matched:
        print("(c) refused the self-signed server: " + matched[0].strip())
        return 0
    tail = " | ".join([line for line in result["output"].splitlines() if line.strip()][-4:])
    print(f"(c) FAIL: position {result['position']:.2f}s, exit {result['returncode']}, output: {tail}")
    return 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mpv", type=Path, default=PREFIX / "bin/mpv")
    parser.add_argument("--runtime", type=Path, default=PREFIX)
    parser.add_argument("--packaging-input", type=Path, default=PACKAGING_INPUT)
    parser.add_argument("--app", type=Path)
    args = parser.parse_args()
    if not args.mpv.is_file():
        raise SystemExit(f"mpv not found: {args.mpv}")
    work = Path(tempfile.mkdtemp(prefix="viptv-certificates-"))
    failures = 0
    try:
        runtime = args.runtime
        if args.app:
            runtime, manifest = macos_packaged_runtime.extract(args.app, work, packaging_input=args.packaging_input)
            print(f"extracted the packaged runtime: {len(manifest['files'])} files equal to the packaging input")
        failures += check_default_certificate_file(runtime)
        failures += check_remote(args.mpv, runtime)
        failures += check_self_signed(args.mpv, runtime, work)
    finally:
        shutil.rmtree(work, ignore_errors=True)
    if failures:
        print(f"FAIL: {failures} certificate checks failed")
        return 1
    print("PASS: the packaged runtime trusts /etc/ssl/cert.pem, plays public HTTPS and refuses a self-signed server")
    return 0


if __name__ == "__main__":
    sys.exit(main())
