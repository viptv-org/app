#!/usr/bin/env python3
"""Browser check: Back and Escape close the topmost panel first, then the page under it.

Serves a built web distribution next to a fake signed-in backend and, in Chromium, opens
each stack of panels in a tab of its own:

- home: the profile menu on Home, then two Backs: the menu closes, then the site is left;
- forward: the profile menu on a page with a Forward entry: Back closes the menu, Forward still works;
- confirm: Back closes the sign-out confirmation in Settings, then leaves Settings;
- jump: history.go(-2) with the profile menu open closes the menu, then goes back one page;
- jump-panels: history.go(-2) over Source details in the source drawer closes both and stays on the title;
- drawer-back, drawer-escape: Source details, the drawer and the title close one press at a time;
- cold-escape: Escape on a title link opened cold, before any click, closes the title once;
- player-back, player-escape: Source details and the player's drawer close, and the player stays.

With --headed, Back, Forward and Escape are real key presses sent by `xdotool`, so Chromium
applies its own rules for which entries Back may skip. Headless runs drive the same history
through the debugger. No real account, server or title is involved.

Usage (after `./gradlew :composeApp:wasmJsBrowserDistribution`; needs `openssl` and `ffmpeg`):

    xvfb-run -a -s "-screen 0 1400x1000x24" python3 tools/web_back_smoke.py --headed \
        --dist composeApp/build/dist/wasmJs/productionExecutable --out /tmp/web-back

Exits 0 when every check passes and writes a screenshot of every step to --out.
"""
import argparse
import subprocess
import sys
import tempfile
from pathlib import Path

from playwright.sync_api import TimeoutError, sync_playwright
from web_media_session_smoke import make_clip
from web_signin_smoke import launch, visible_box, wait_until
from web_url_routes_smoke import FILM, RELATED, patch_backend

CLIP_SECONDS = 60
OUTSIDE = "/site.webmanifest"
TITLE = f"/title/movie/{FILM}?provider=stremio"
RELATED_TITLE = f"/title/movie/{RELATED}?provider=stremio"
MENU = "Switch profile"
DRAWER = "Choose a source"
SOURCE_DETAILS = "Source details"
SIGN_OUT = "Sign out of VIPTV on this device?"


def stream(number):
    return {"id": f"s{number}", "source_addon_id": "fixture", "name": f"Fixture source {number}",
            "description": f"Smoke.Film.2024.1080p.WEB-DL.{number}", "quality_height": 1080, "delivery": "direct"}


def add_playback(server, clip):
    """Every title has four sources, and each of them plays the generated clip."""
    handler = server.RequestHandlerClass
    plain_get, plain_post = handler.do_GET, handler.do_POST

    def do_get(self):
        if self.path.split("?", 1)[0] != "/clip.webm":
            return plain_get(self)
        self.send_response(200)
        self.send_header("Content-Type", "video/webm")
        self.send_header("Content-Length", str(len(clip)))
        self.end_headers()
        self.wfile.write(clip)

    def do_post(self):
        path = self.path.split("?", 1)[0]
        if path not in ("/api/streams", "/api/playback"):
            return plain_post(self)
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if path == "/api/streams":
            return self.reply_json(200, {"id": "job", "done": True, "streams": [stream(n) for n in range(1, 5)]})
        url = f"https://127.0.0.1:{server.server_port}/clip.webm"
        return self.reply_json(200, {"id": "smoke-playback", "status": "ready", "renew_after_seconds": 20,
                                     "delivery": {"kind": "gateway", "url": url, "format": "mp4", "duration": CLIP_SECONDS}})

    handler.do_GET, handler.do_POST = do_get, do_post


class MissingControl(Exception):
    pass


class Tab:
    def __init__(self, context, origin, name, args, check):
        self.page = context.new_page()
        self.page.set_default_navigation_timeout(30000)
        self.page.set_default_timeout(1000)
        self.origin, self.name, self.args, self.steps = origin, name, args, 0
        self.check = lambda ok, message: check(ok, f"[{name}] {message}")
        self.page.goto(origin + OUTSIDE)

    def open(self, path, label):
        self.page.goto(self.origin + path)
        self.until(lambda: self.shows(label), f"{path} opens", 30000)
        self.page.wait_for_timeout(800)

    def box(self, name):
        """A node can go between counting and measuring it: that reads as not shown."""
        try:
            return visible_box(self.page.get_by_label(name, exact=True)) or visible_box(self.page.get_by_text(name, exact=True))
        except TimeoutError:
            return None

    def shows(self, name):
        return self.box(name) is not None

    def address(self):
        return self.page.evaluate("location.pathname + location.search")

    def until(self, condition, message, timeout_ms=5000):
        ok = wait_until(self.page, condition, timeout_ms)
        self.page.wait_for_timeout(500)
        self.steps += 1
        self.page.screenshot(path=str(self.args.out / f"{self.name}-{self.steps:02}.png"), timeout=20000)
        return self.check(ok and condition(), f"{message} ({self.address()})")

    def click(self, name, left=0):
        wait_until(self.page, lambda: self.shows(name), 10000)
        box = self.box(name)
        if box is None:
            raise MissingControl(name)
        self.page.mouse.click(box["x"] + box["width"] / 2 - left, box["y"] + box["height"] / 2)
        self.page.wait_for_timeout(600)

    def press(self, real, headless):
        if self.args.headed:
            subprocess.run(["xdotool", "key", "--delay", "80", real], check=True)
        else:
            headless()
        self.page.wait_for_timeout(700)

    def back(self):
        self.press("alt+Left", lambda: self.page.evaluate("history.back()"))

    def forward(self):
        self.press("alt+Right", lambda: self.page.evaluate("history.forward()"))

    def escape(self):
        self.press("Escape", lambda: self.page.keyboard.press("Escape", delay=80))

    def jump(self, delta):
        self.page.evaluate(f"history.go({delta})")
        self.page.wait_for_timeout(1500)

    def at(self, path, *shown, hidden=()):
        return lambda: self.address() == path and all(map(self.shows, shown)) and not any(map(self.shows, hidden))

    def open_menu(self):
        self.click("Profile menu")
        self.until(lambda: self.shows(MENU), "the profile menu opens")

    def open_source_details(self):
        self.until(lambda: self.shows(DRAWER), "the source drawer opens")
        self.click("More actions")
        self.click(SOURCE_DETAILS)
        self.until(lambda: self.shows(SOURCE_DETAILS), "Source details open over the drawer")


def home(tab):
    tab.open("/", "Profile menu")
    tab.open_menu()
    tab.back()
    tab.until(tab.at("/", "Profile menu", hidden=[MENU]), "Back closes the menu and stays on Home")
    tab.back()
    tab.until(tab.at(OUTSIDE), "the next Back leaves the site")


def forward(tab):
    tab.open("/", "Profile menu")
    tab.click("Movies")
    tab.click("Series")
    tab.back()
    tab.until(tab.at("/movies"), "Back returns to Movies")
    tab.open_menu()
    tab.back()
    tab.until(tab.at("/movies", hidden=[MENU]), "Back closes the menu and stays on Movies")
    tab.forward()
    tab.until(tab.at("/series"), "Forward still reaches Series")


def confirm(tab):
    tab.open("/", "Profile menu")
    tab.click("Profile menu")
    tab.click("Settings")
    tab.until(lambda: tab.address().startswith("/settings"), "Settings open")
    settings = tab.address()
    tab.page.mouse.move(160, 600)
    tab.page.mouse.wheel(0, 600)
    tab.page.wait_for_timeout(800)
    tab.click("Sign out")
    tab.until(lambda: tab.shows(SIGN_OUT), "the sign-out confirmation opens")
    tab.back()
    tab.until(tab.at(settings, "Settings", hidden=[SIGN_OUT]), "Back closes the confirmation and stays in Settings")
    tab.back()
    tab.until(tab.at("/"), "the next Back returns Home")


def jump(tab):
    tab.open("/", "Profile menu")
    tab.click("Movies")
    tab.click("Series")
    tab.open_menu()
    tab.jump(-2)
    tab.until(tab.at("/movies", hidden=[MENU]), "two steps close the menu, then go back one page")


def jump_panels(tab):
    tab.open(TITLE, "Related Smoke Film")
    tab.click("Related Smoke Film")
    tab.until(tab.at(RELATED_TITLE), "the related title opens")
    tab.click("Choose source")
    tab.open_source_details()
    tab.jump(-2)
    tab.until(tab.at(RELATED_TITLE, "Choose source", hidden=[SOURCE_DETAILS, DRAWER]), "two steps close Source details and the drawer")


def drawer(press):
    def scenario(tab):
        tab.open(TITLE, "Related Smoke Film")
        tab.click("Choose source")
        tab.open_source_details()
        press(tab)
        tab.until(tab.at(TITLE, DRAWER, hidden=[SOURCE_DETAILS]), "the first press closes only Source details")
        press(tab)
        tab.until(tab.at(TITLE, "Choose source", hidden=[DRAWER]), "the second closes only the drawer")
        press(tab)
        tab.until(tab.at("/", "Profile menu", hidden=["Choose source"]), "the third closes the title")
    return scenario


def cold_escape(tab):
    tab.open(TITLE, "Related Smoke Film")
    tab.escape()
    tab.until(tab.at("/", "Profile menu", hidden=["Choose source"]), "Escape before any click closes the title")
    tab.escape()
    tab.until(tab.at("/", "Profile menu"), "another Escape stays on Home")


def player(press):
    def scenario(tab):
        tab.open(TITLE, "Related Smoke Film")
        tab.click("Choose source")
        tab.until(lambda: tab.shows(DRAWER), "the source drawer opens")
        tab.click("More actions", left=300)
        playing = f"/watch/movie/{FILM}?provider=stremio"
        tab.until(lambda: tab.address() == playing and not tab.shows(DRAWER), "the player opens")
        tab.page.mouse.move(640, 400)
        tab.click("fixture")
        tab.open_source_details()
        press(tab)
        tab.until(tab.at(playing, DRAWER, hidden=[SOURCE_DETAILS]), "the first press closes only Source details")
        press(tab)
        tab.until(tab.at(playing, hidden=[DRAWER]), "the second closes only the drawer")
    return scenario


SCENARIOS = {
    "home": home, "forward": forward, "confirm": confirm, "jump": jump, "jump-panels": jump_panels,
    "drawer-back": drawer(Tab.back), "drawer-escape": drawer(Tab.escape),
    "cold-escape": cold_escape,
    "player-back": player(Tab.back), "player-escape": player(Tab.escape),
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dist", type=Path, default=Path("composeApp/build/dist/wasmJs/productionExecutable"))
    parser.add_argument("--out", type=Path, default=Path("/tmp/web-back"))
    parser.add_argument("--scenario", action="append", choices=SCENARIOS, help="Run only this one, repeatable")
    parser.add_argument("--headed", action="store_true", help="Press real keys; needs a display and xdotool")
    parser.add_argument("--browser-arg", action="append", default=[])
    parser.add_argument("--chromium")
    args = parser.parse_args()
    args.browser_arg.append("--autoplay-policy=no-user-gesture-required")
    args.out.mkdir(parents=True, exist_ok=True)
    failures = []

    def check(ok, message):
        print(("PASS " if ok else "FAIL ") + message, flush=True)
        if not ok:
            failures.append(message)
        return ok

    with tempfile.TemporaryDirectory() as keys, sync_playwright() as p:
        server = patch_backend()(args.dist.resolve(), [], Path(keys), {"profile": "smoke-profile"})
        add_playback(server, make_clip(Path(keys), CLIP_SECONDS))
        browser = launch(p, args)
        for name in args.scenario or SCENARIOS:
            context = browser.new_context(ignore_https_errors=True, viewport={"width": 1280, "height": 800})
            tab = Tab(context, f"https://127.0.0.1:{server.server_port}", name, args, check)
            errors = []
            tab.page.on("pageerror", lambda error: errors.append(str(error)))
            try:
                SCENARIOS[name](tab)
            except MissingControl as control:
                tab.check(False, f"'{control}' is on the page")
            for error in errors:
                print(f"NOTE [{name}] page error: {error}", flush=True)
            context.close()
        browser.close()
        server.shutdown()
        server.check_errors(check)

    print(f"{len(failures)} failure(s)")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
