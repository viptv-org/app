#!/usr/bin/env python3
"""Browser check: every web screen has a real URL that survives reload, Back/Forward and a new tab.

Serves a built web distribution next to a fake signed-in backend and, in Chromium:

1. opens /movies cold, reloads, and stays on /movies;
2. clicks Series, then Back and Forward walk /movies <-> /series;
3. opens a title link cold, shows that title, reloads onto it, and Back goes Home;
4. opens /search?q=... and searches for that term;
5. opens the related title in place, then Back and Forward return to each title;
6. opens an unknown path and lands on /;
7. Ctrl-click and middle-click on a related-title card open its URL in a new tab, leaving the page as it was.

No real account or server is involved: every /api request is answered here.

Usage (after `./gradlew :composeApp:wasmJsBrowserDistribution`):

    python3 tools/web_url_routes_smoke.py \
        --dist composeApp/build/dist/wasmJs/productionExecutable --out /tmp/web-url-routes

Exits 0 when every check passes and writes screenshots to --out.
"""
import argparse
import json
import re
import sys
import tempfile
from http.server import BaseHTTPRequestHandler
from pathlib import Path

from playwright.sync_api import sync_playwright
from web_signin_smoke import CANVAS_COUNT, LOG_LOCK, click_control, launch, visible_box, wait_until

FILM = "smoke-film"
RELATED = "related-film"


def card(identifier, title):
    return {"identity": {"id": identifier, "kind": "movie", "ids": []}, "provider_id": "stremio", "title": title, "badges": []}


def signed_in(handler: BaseHTTPRequestHandler, path: str):
    """Answers for a visitor who is already signed in with a profile; None leaves the request to the sign-in fake."""
    if path == "/api/auth/status":
        return 200, {"authenticated": True, "csrf_token": "smoke-csrf"}
    if path == "/api/bootstrap":
        return 200, {"identity": {"csrf_token": "smoke-csrf", "profiles": [{"id": "smoke-profile", "name": "Smoke QA"}],
                                  "profile_id": "smoke-profile"}}
    if path == f"/api/meta/movie/{FILM}":
        return 200, {"item": card(FILM, "Smoke Film Title"), "episodes": [], "recommendations": [card(RELATED, "Related Smoke Film")]}
    if path == f"/api/meta/movie/{RELATED}":
        return 200, {"item": card(RELATED, "Related Smoke Film"), "episodes": []}
    if path.startswith("/api/meta/"):
        return 404, {"error": "Not found"}
    return None


def patch_backend():
    """Wrap the sign-in smoke's fake so it answers as a signed-in visitor first."""
    import web_signin_smoke

    original = web_signin_smoke.fake_backend

    def backend(dist, log, keys, session):
        server = original(dist, log, keys, session)
        handler = server.RequestHandlerClass
        plain_get = handler.do_GET

        def do_get(self):
            path = self.path.split("?", 1)[0]
            answer = signed_in(self, path) if path.startswith("/api/") else None
            if answer is None:
                return plain_get(self)
            self.record()
            return self.reply_json(*answer)

        handler.do_GET = do_get
        return server

    return backend


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dist", type=Path, default=Path("composeApp/build/dist/wasmJs/productionExecutable"))
    parser.add_argument("--out", type=Path, default=Path("/tmp/web-url-routes"))
    parser.add_argument("--headed", action="store_true")
    parser.add_argument("--browser-arg", action="append", default=[])
    parser.add_argument("--chromium")
    parser.add_argument("--width", type=int, default=1440)
    parser.add_argument("--height", type=int, default=900)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    failures = []

    def check(ok, message):
        print(("PASS " if ok else "FAIL ") + message, flush=True)
        if not ok:
            failures.append(message)
        return ok

    log = []
    with tempfile.TemporaryDirectory() as keys, sync_playwright() as p:
        server = patch_backend()(args.dist.resolve(), log, Path(keys), {"profile": "smoke-profile"})
        origin = f"https://127.0.0.1:{server.server_port}"
        browser = launch(p, args)
        context = browser.new_context(ignore_https_errors=True, viewport={"width": args.width, "height": args.height})
        page = context.new_page()
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        shot = lambda name: page.screenshot(path=str(args.out / f"{name}.png"))
        address = lambda: page.evaluate("location.pathname + location.search")

        def ready():
            return wait_until(page, lambda: page.evaluate(CANVAS_COUNT) > 0 and page.get_by_text("Smoke QA").count() + page.get_by_label("Series").count() > 0)

        def settled(expected, timeout_ms=15000):
            return wait_until(page, lambda: address() == expected, timeout_ms)

        def text(value, timeout_ms=20000):
            return wait_until(page, lambda: page.get_by_text(value).count() > 0, timeout_ms)

        def requested(path):
            with LOG_LOCK:
                return any(entry["path"] == path for entry in log)

        page.goto(origin + "/movies")
        ready()
        page.wait_for_timeout(1500)
        check(settled("/movies"), f"a cold /movies link stays on /movies ({address()})")
        page.reload(); ready(); page.wait_for_timeout(1500)
        check(settled("/movies"), f"reload keeps /movies ({address()})")
        shot("01-movies")

        if click_control(page, check, "nav", "Series", 500):
            check(settled("/series"), f"opening Series moves the address to /series ({address()})")
            page.go_back(); check(settled("/movies"), f"Back returns to /movies ({address()})")
            page.go_forward(); check(settled("/series"), f"Forward returns to /series ({address()})")

        title_path = f"/title/movie/{FILM}?provider=stremio"
        page.goto(origin + title_path)
        ready()
        check(text("Smoke Film Title"), "a cold title link opens that title")
        check(settled(title_path), f"the title keeps its address ({address()})")
        shot("02-title")
        page.reload(); ready()
        check(text("Smoke Film Title"), "reload reopens the title")
        check(settled(title_path), f"reload keeps the title address ({address()})")

        related = page.get_by_text("Related Smoke Film")
        if check(text("Related Smoke Film"), "the related card is on the title page"):
            box = visible_box(related)
            at = (box["x"] + box["width"] / 2, box["y"] + box["height"] / 2)

            def ctrl_click():
                page.keyboard.down("Control")
                page.mouse.click(*at)
                page.keyboard.up("Control")

            for label, click in (("Ctrl-click", ctrl_click), ("Middle-click", lambda: page.mouse.click(*at, button="middle"))):
                try:
                    with context.expect_page(timeout=10000) as opened:
                        click()
                    tab = opened.value
                    tab.wait_for_url(re.compile(rf"^{re.escape(origin)}/title/movie/{re.escape(RELATED)}(\?|$)"), timeout=10000)
                    check(tab.url.startswith(origin + f"/title/movie/{RELATED}"), f"{label} opens the card in a new tab ({tab.url})")
                    tab.close()
                except Exception as error:
                    check(False, f"{label} opens the card in a new tab ({error})")
                page.wait_for_timeout(500)
                check(address() == title_path, f"{label} leaves this tab on the title ({address()})")

        page.go_back()
        check(settled("/"), f"Back from a cold title goes Home ({address()})")
        page.wait_for_timeout(1500)
        if click_control(page, check, "nav", "Movies", 500):
            check(settled("/movies"), f"opening Movies from Home moves the address to /movies ({address()})")
            page.go_back(); check(settled("/"), f"Back returns Home ({address()})")
            page.go_forward(); check(settled("/movies"), f"Forward returns to /movies ({address()})")

        page.goto(origin + "/search?q=dune"); ready()
        check(settled("/search?q=dune"), f"a search link keeps its query ({address()})")
        check(wait_until(page, lambda: requested("/api/discover")), "the search link searched")
        shot("03-search")

        page.goto(origin + title_path); ready()
        if check(text("Related Smoke Film"), "the related card is on the reopened title page"):
            box = visible_box(page.get_by_text("Related Smoke Film"))
            page.mouse.click(box["x"] + box["width"] / 2, box["y"] + box["height"] / 2)
            related_path = f"/title/movie/{RELATED}?provider=stremio"
            check(settled(related_path), f"opening the related title moves the address ({address()})")
            page.go_back()
            check(settled(title_path), f"Back returns to the first title ({address()})")
            check(text("Smoke Film Title"), "Back shows the first title again")
            page.go_forward()
            check(settled(related_path), f"Forward returns to the related title ({address()})")
            check(text("Related Smoke Film"), "Forward shows the related title again")
            shot("05-title-forward")

        page.goto(origin + "/no/such/page"); ready()
        check(settled("/"), f"an unknown path falls back to Home ({address()})")
        shot("04-unknown")

        check(not errors, f"no page errors {errors}")
        browser.close()
        server.shutdown()
        server.check_errors(check)

    print(f"{len(failures)} failure(s)")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
