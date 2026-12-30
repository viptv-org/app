#!/usr/bin/env python3
"""Browser smoke check: a film whose source is cut off fails at its place instead of counting as watched.

Serves a built web distribution over HTTPS next to generated WebM clips, opens the built-in
playback QA screen (`#playback-qa`) once per clip, side by side, and checks that

1. a clip without a known size that is cut shows the failure page with the place of the cut,
2. a whole clip without a known size shows the end panel,
3. a whole long clip that is skipped to its last seconds shows the end panel,
4. a clip that names neither its size nor its length shows the end panel,
5. the cut clip shows the end panel while a TV plays it over AirPlay, because the page may have
   missed the TV's last minutes. Safari's AirPlay calls are faked, no TV is involved.

No account or real server is involved. The web app accepts only an HTTPS origin, so the
fake server uses a throwaway self-signed certificate (needs `openssl` and `ffmpeg`) that
the browser is told to accept.

Usage (after `./gradlew :composeApp:wasmJsBrowserDistribution`):

    python3 tools/web_source_cut_smoke.py \
        --dist composeApp/build/dist/wasmJs/productionExecutable \
        --out /tmp/web-source-cut
"""
import argparse
import mimetypes
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from playwright.sync_api import sync_playwright
from web_smoke_server import SmokeHandler, serve_https

FLOWER_URL = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
CUT_SECONDS = 8
SHORT_SECONDS = 5
SKIP_TO_SECONDS = 96
LONG_SECONDS = 100
FAILURE_PAGE = "This source stopped working"
END_PANEL = "Finished watching"
PLACE = re.compile(r"continue from (\d+):(\d+)")

MEDIA_HANDLERS = """(() => {
  const session = navigator.mediaSession, install = session.setActionHandler.bind(session);
  session.setActionHandler = (action, handler) => {
    (window.__viptvMedia ??= {})[action] = handler;
    return install(action, handler);
  };
  document.addEventListener('playing', () => { window.__viptvStarted = true; }, true);
})()"""

PLAYS_ON_TV = """(() => {
  let onTv = false;
  HTMLVideoElement.prototype.webkitShowPlaybackTargetPicker = () => {};
  Object.defineProperty(HTMLVideoElement.prototype, 'webkitCurrentPlaybackTargetIsWireless', { get: () => onTv });
  document.addEventListener('playing', event => {
    onTv = true;
    event.target.dispatchEvent(new Event('webkitcurrentplaybacktargetiswirelesschanged'));
  }, { capture: true, once: true });
})()"""


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], check=True)


def make_clips(folder: Path):
    """A short film and the same picture repeated into a long one, which is much faster than encoding it."""
    short, long, no_length = folder / "short.webm", folder / "long.webm", folder / "no-length.webm"
    ffmpeg("-f", "lavfi", "-i", "testsrc=size=320x180:rate=10", "-f", "lavfi", "-i", "sine=frequency=440",
           "-t", str(SHORT_SECONDS), "-c:v", "libvpx", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "50k", "-c:a", "libopus", str(short))
    ffmpeg("-stream_loop", str(LONG_SECONDS // SHORT_SECONDS), "-i", str(short), "-t", str(LONG_SECONDS), "-c", "copy", "-cues_to_front", "1", str(long))
    ffmpeg("-i", str(short), "-c", "copy", "-live", "1", str(no_length))
    return long.read_bytes(), short.read_bytes(), no_length.read_bytes()


def static_server(dist: Path, long: bytes, short: bytes, no_length: bytes, keys: Path):
    unsized = {"/cut.webm": long[:len(long) * CUT_SECONDS // LONG_SECONDS], "/whole.webm": short, "/no-length.webm": no_length}

    class Handler(SmokeHandler):
        def do_GET(self):
            path = self.path.split("?", 1)[0]
            if path in unsized:
                self.answer("video/webm", unsized[path])
            elif path == "/skipped.webm":
                asked = re.match(r"bytes=(\d+)", self.headers.get("Range") or "")
                start = int(asked[1]) if asked else 0
                self.answer("video/webm", long[start:], {
                    "Accept-Ranges": "bytes", "Content-Length": str(len(long) - start),
                    "Content-Range": f"bytes {start}-{len(long) - 1}/{len(long)}"}, status=206)
            else:
                file = (dist / path.lstrip("/")).resolve()
                if not file.is_file() or dist not in file.parents:
                    file = dist / "index.html"
                kind = "application/wasm" if file.suffix == ".wasm" else mimetypes.guess_type(file.name)[0]
                data = file.read_bytes()
                self.answer(kind or "application/octet-stream", data, {"Content-Length": str(len(data))})

        def answer(self, kind, body, headers=None, status=200):
            self.send_response(status)
            for name, value in {"Content-Type": kind, "Connection": "close", **(headers or {})}.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

    return serve_https(Handler, keys)


def launch(p, args):
    """Playwright's own Chromium, else the one named by --chromium."""
    return p.chromium.launch(headless=not args.headed, executable_path=args.chromium,
                             args=["--autoplay-policy=no-user-gesture-required"] + args.browser_arg)


def open_player(browser, origin, clip, on_tv=False):
    page = browser.new_context(ignore_https_errors=True, viewport={"width": 1280, "height": 720}).new_page()
    page.errors = []
    page.on("pageerror", lambda error: page.errors.append(str(error)))
    page.add_init_script(MEDIA_HANDLERS)
    if on_tv:
        page.add_init_script(PLAYS_ON_TV)
    page.route(FLOWER_URL, lambda route: route.fulfill(status=302, headers={"Location": origin + clip}))
    page.goto(origin + "/#playback-qa", wait_until="commit")
    return page


def wait_for(pages, condition, seconds):
    deadline = time.monotonic() + seconds
    waiting = dict(pages)
    while waiting and time.monotonic() < deadline:
        waiting = {name: page for name, page in waiting.items() if not condition(page)}
        next(iter(pages.values())).wait_for_timeout(200)
    return waiting


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dist", type=Path, default=Path("composeApp/build/dist/wasmJs/productionExecutable"))
    parser.add_argument("--out", type=Path, default=Path("/tmp/web-source-cut"))
    parser.add_argument("--headed", action="store_true")
    parser.add_argument("--browser-arg", action="append", default=[], help="Extra Chromium flag, repeatable")
    parser.add_argument("--chromium", help="Chromium executable; default: Playwright's own")
    args = parser.parse_args()
    dist = args.dist.resolve()
    if not (dist / "index.html").is_file():
        sys.exit(f"No web build at {dist}; run ./gradlew :composeApp:wasmJsBrowserDistribution")
    args.out.mkdir(parents=True, exist_ok=True)
    failures = []

    def check(ok, message):
        print(("PASS " if ok else "FAIL ") + message, flush=True)
        if not ok:
            failures.append(message)

    keys = Path(tempfile.mkdtemp(prefix="web-source-cut-"))
    server = None
    try:
        server = static_server(dist, *make_clips(keys), keys)
        origin = f"https://127.0.0.1:{server.server_port}"
        with sync_playwright() as p:
            browser = launch(p, args)
            pages = {name: open_player(browser, origin, f"/{name}.webm") for name in ("cut", "whole", "skipped", "no-length")}
            pages["on-tv"] = open_player(browser, origin, "/cut.webm", on_tv=True)
            silent = wait_for(pages, lambda page: page.evaluate(
                "() => window.__viptvStarted || (window.__viptvMedia?.play?.({}), false)"), 40)
            check(not silent, f"every clip starts ({', '.join(silent) or 'all'})")
            pages["skipped"].evaluate("seconds => window.__viptvMedia.seekto({ action: 'seekto', seekTime: seconds })", SKIP_TO_SECONDS)
            wait_for(pages, lambda page: page.get_by_text(FAILURE_PAGE).count() or page.get_by_text(END_PANEL).count(), 40)
            for name, page in pages.items():
                failed, ended = page.get_by_text(FAILURE_PAGE).count() > 0, page.get_by_text(END_PANEL).count() > 0
                page.screenshot(path=str(args.out / f"{name}.png"))
                if name != "cut":
                    check(ended and not failed, f"[{name}] the end panel is shown")
                else:
                    check(failed and not ended, f"[{name}] the failure page is shown, not the end panel")
                    place = page.get_by_text(PLACE)
                    minutes, seconds = PLACE.search(place.first.inner_text()).groups() if place.count() else (0, 0)
                    at = int(minutes) * 60 + int(seconds)
                    check(2 <= at <= CUT_SECONDS + 4, f"[{name}] the page names the place of the cut ({at} s)")
                check(not page.errors, f"[{name}] no page errors ({sorted(set(page.errors))})")
            browser.close()
        server.check_errors(check)
    finally:
        if server:
            server.shutdown()
        shutil.rmtree(keys, ignore_errors=True)
    print(f"screenshots in {args.out}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
