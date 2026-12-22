#!/usr/bin/env python3
"""Browser smoke check: the web player feeds the OS Media Session (app#1684).

Serves a built web distribution over HTTPS next to a generated WebM clip, opens the
built-in playback QA screen (`#playback-qa`) with a wrapped `navigator.mediaSession`,
and checks that

1. the session metadata shows the playing title while the player is open,
2. the registered action handlers are the transport actions the player supports
   (play, pause, seekto) and not unsupported ones (next/previous on a movie),
3. invoking the registered play, pause and seekto handlers drives the `<video>`
   element and the playback state the controller reports,
4. the position state carries the finite duration and the playback rate,
5. playback ending clears the metadata, handlers and playback state.

No account or real server is involved. The web app accepts only an HTTPS origin, so
the fake server uses a throwaway self-signed certificate (needs `openssl` and
`ffmpeg`) that the browser is told to accept.

Usage (after `./gradlew :composeApp:wasmJsBrowserDistribution`):

    python3 tools/web_media_session_smoke.py \
        --dist composeApp/build/dist/wasmJs/productionExecutable \
        --out /tmp/web-media-session
"""
import argparse
import json
import mimetypes
import re
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from playwright.sync_api import sync_playwright

FLOWER_URL = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
TITLE = "Flower · Public QA clip"

MEDIA_SESSION_WRAPPER = """(() => {
  const state = { metadata: null, playbackState: 'none', position: null, handlers: {}, installed: [] };
  window.__viptvMediaSession = state;
  const session = navigator.mediaSession;
  if (!session) return;
  const setActionHandler = session.setActionHandler.bind(session);
  const setPositionState = session.setPositionState.bind(session);
  const wrapper = {
    get metadata() { return session.metadata; },
    set metadata(value) {
      state.metadata = value ? {
        title: value.title,
        artist: value.artist,
        album: value.album,
        artwork: Array.from(value.artwork || []).map(art => ({ src: art.src, sizes: art.sizes || '' })),
      } : null;
      session.metadata = value;
    },
    get playbackState() { return session.playbackState; },
    set playbackState(value) { state.playbackState = value; session.playbackState = value; },
    setActionHandler(action, handler) {
      if (handler) {
        state.handlers[action] = handler;
        if (!state.installed.includes(action)) state.installed.push(action);
      } else {
        delete state.handlers[action];
        state.installed = state.installed.filter(entry => entry !== action);
      }
      return setActionHandler(action, handler);
    },
    setPositionState(value) {
      state.position = value ? { duration: value.duration, playbackRate: value.playbackRate, position: value.position } : null;
      return value ? setPositionState(value) : setPositionState();
    },
  };
  Object.defineProperty(navigator, 'mediaSession', { configurable: true, get: () => wrapper });
  window.__viptvFireMediaAction = (action, details) => {
    const handler = state.handlers[action];
    if (!handler) return false;
    handler(details || {});
    return true;
  };
})()"""


def launch(p, args):
    """Playwright's own Chromium, else the newest numbered build in its cache (the Python package may pin an absent one)."""
    options = {"headless": not args.headed,
               "args": ["--autoplay-policy=no-user-gesture-required"] + args.browser_arg}
    if args.chromium:
        return p.chromium.launch(executable_path=args.chromium, **options)
    try:
        return p.chromium.launch(**options)
    except Exception:
        cache = Path.home() / ".cache" / "ms-playwright"
        builds = [c for c in cache.glob("chromium-*/chrome-linux*/chrome") if re.fullmatch(r"chromium-\d+", c.parts[-3])]
        if not builds:
            raise
        newest = max(builds, key=lambda c: int(c.parts[-3].split("-")[1]))
        return p.chromium.launch(executable_path=str(newest), **options)


def make_clip(directory: Path, seconds=5) -> bytes:
    path = directory / "clip.webm"
    subprocess.run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "testsrc=size=320x180:rate=15",
        "-f", "lavfi", "-i", "sine=frequency=440",
        "-t", str(seconds), "-c:v", "libvpx", "-b:v", "200k", "-c:a", "libopus", str(path),
    ], check=True)
    return path.read_bytes()


def static_server(dist: Path, clip: bytes, keys: Path):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            path = self.path.split("?", 1)[0]
            if path == "/clip.webm":
                start, end, status = 0, len(clip) - 1, 200
                requested = self.headers.get("Range")
                if requested and requested.startswith("bytes="):
                    first, _, last = requested[6:].partition("-")
                    if first:
                        start = int(first)
                    if last:
                        end = min(int(last), len(clip) - 1)
                    status = 206
                body = clip[start:end + 1]
                self.send_response(status)
                self.send_header("Content-Type", "video/webm")
                self.send_header("Accept-Ranges", "bytes")
                if status == 206:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{len(clip)}")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            file = (dist / path.lstrip("/")).resolve()
            if not file.is_file() or dist not in file.parents:
                file = dist / "index.html"
            data = file.read_bytes()
            kind = "application/wasm" if file.suffix == ".wasm" else (mimetypes.guess_type(file.name)[0] or "application/octet-stream")
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-subj", "/CN=127.0.0.1",
                    "-keyout", str(keys / "key.pem"), "-out", str(keys / "cert.pem")], check=True, capture_output=True)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(keys / "cert.pem", keys / "key.pem")
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dist", type=Path, default=Path("composeApp/build/dist/wasmJs/productionExecutable"))
    parser.add_argument("--out", type=Path, default=Path("/tmp/web-media-session"))
    parser.add_argument("--headed", action="store_true")
    parser.add_argument("--browser-arg", action="append", default=[], help="Extra Chromium flag, repeatable")
    parser.add_argument("--chromium", help="Chromium executable; default: Playwright's own, else the newest in ~/.cache/ms-playwright")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=720)
    args = parser.parse_args()
    dist = args.dist.resolve()
    if not (dist / "index.html").is_file():
        sys.exit(f"No web build at {dist}; run ./gradlew :composeApp:wasmJsBrowserDistribution")
    args.out.mkdir(parents=True, exist_ok=True)
    keys = Path(tempfile.mkdtemp(prefix="web-media-session-"))
    clip = make_clip(keys)
    server = static_server(dist, clip, keys)
    origin = f"https://127.0.0.1:{server.server_port}"
    failures = []

    def check(ok, message):
        print(("PASS " if ok else "FAIL ") + message)
        if not ok:
            failures.append(message)
        return ok

    try:
        with sync_playwright() as p:
            browser = launch(p, args)
            context = browser.new_context(ignore_https_errors=True, viewport={"width": args.width, "height": args.height})
            page = context.new_page()
            page.add_init_script(MEDIA_SESSION_WRAPPER)
            page.route(FLOWER_URL, lambda route: route.fulfill(status=302, headers={"Location": origin + "/clip.webm"}))
            try:
                page.goto(origin + "/#playback-qa")
                page.wait_for_function(
                    "() => { const state = window.__viptvMediaSession; const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(state && video && state.metadata && state.metadata.title === %s); }" % json.dumps(TITLE),
                    timeout=60000)
                check(True, "the playing title reaches navigator.mediaSession.metadata")
                installed = sorted(page.evaluate("window.__viptvMediaSession.installed"))
                check(installed == ["pause", "play", "seekto"], f"a movie registers only the transport actions the player supports ({installed})")
                check(page.evaluate("window.__viptvMediaSession.playbackState") == "paused", "the session starts paused")
                fired = page.evaluate("window.__viptvFireMediaAction('play', {})")
                check(fired, "the play handler is registered")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && !video.paused && video.currentTime > 0.1); }", timeout=15000)
                check(True, "the play handler starts the video")
                page.wait_for_function("() => window.__viptvMediaSession.playbackState === 'playing'", timeout=15000)
                check(True, "the session reports playing")
                page.wait_for_function(
                    "() => { const position = window.__viptvMediaSession.position;"
                    " return Boolean(position && Number.isFinite(position.duration) && position.duration > 4 && position.duration < 6); }",
                    timeout=15000)
                position = page.evaluate("window.__viptvMediaSession.position")
                check(position["playbackRate"] == 1 and 0 <= position["position"] <= position["duration"],
                      f"the position state carries the finite duration, progress and rate ({position})")
                page.screenshot(path=str(args.out / "media-session.png"))
                page.evaluate("window.__viptvFireMediaAction('pause', {})")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && video.paused); }", timeout=15000)
                page.wait_for_function("() => window.__viptvMediaSession.playbackState === 'paused'", timeout=15000)
                check(True, "the pause handler pauses the video and the session reports paused")
                page.evaluate("window.__viptvFireMediaAction('play', {})")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && !video.paused); }", timeout=15000)
                page.wait_for_function("() => window.__viptvMediaSession.playbackState === 'playing'", timeout=15000)
                fired = page.evaluate("window.__viptvFireMediaAction('seekto', {seekTime: 2.0})")
                check(fired, "the seekto handler is registered")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && video.currentTime >= 1.9 && video.currentTime < 4.5); }", timeout=15000)
                check(True, "the seekto handler seeks the video")
                page.wait_for_timeout(250)
                page.evaluate("window.__viptvFireMediaAction('pause', {})")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && video.paused); }", timeout=15000)
                page.wait_for_function("() => window.__viptvMediaSession.playbackState === 'paused'", timeout=15000)
                paused_at = page.evaluate(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " const position = window.__viptvMediaSession.position;"
                    " return { video: video.currentTime, position: position && position.position }; }")
                check(paused_at["position"] is not None and abs(paused_at["position"] - paused_at["video"]) < 1
                      and paused_at["position"] >= 1.9, f"pausing keeps the current position state ({paused_at})")
                page.evaluate("window.__viptvFireMediaAction('play', {})")
                page.wait_for_function(
                    "() => { const video = document.querySelector('#viptv-video-layer video');"
                    " return Boolean(video && !video.paused); }", timeout=15000)
                page.wait_for_function(
                    "() => { const state = window.__viptvMediaSession; return state.metadata === null"
                    " && state.playbackState === 'none' && state.installed.length === 0; }", timeout=20000)
                check(True, "playback ending clears metadata, handlers and playback state")
            finally:
                context.close()
                browser.close()
    finally:
        server.shutdown()
        shutil.rmtree(keys, ignore_errors=True)
    print(f"screenshot in {args.out}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
