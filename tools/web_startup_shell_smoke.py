#!/usr/bin/env python3
"""Exercise the source HTML startup lifecycle over HTTPS without building Wasm."""
import argparse
import tempfile
from pathlib import Path

from playwright.sync_api import expect, sync_playwright
from web_webgl2_fallback_smoke import static_server


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--resources', type=Path, default=Path('composeApp/src/wasmJsMain/resources'))
    parser.add_argument('--chromium', default='/usr/bin/chromium')
    parser.add_argument('--bundle', type=Path, help='Also verify the first draw of an isolated built Wasm distribution')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temporary, sync_playwright() as playwright:
        server = static_server(args.resources.resolve(), Path(temporary))
        browser = playwright.chromium.launch(executable_path=args.chromium, headless=True)
        try:
            origin = f'https://127.0.0.1:{server.server_port}'
            for outcome in ('ready', 'script-error', 'initialization-error', 'no-webgl2', 'unsupported-wasm',
                            'runtime-trap', 'context-lost', 'nested-route'):
                context = browser.new_context(ignore_https_errors=True)
                page = context.new_page()
                if outcome == 'no-webgl2':
                    page.add_init_script("HTMLCanvasElement.prototype.getContext = function () { return null; }")
                if outcome == 'unsupported-wasm':
                    page.add_init_script("WebAssembly.validate = function () { return false; }")
                pending = []
                page.route('**/composeApp.js', lambda route: pending.append(route))
                try:
                    page.goto(origin + ('/library/movies/42' if outcome == 'nested-route' else ''), wait_until='commit')
                    if outcome == 'unsupported-wasm':
                        notice = page.get_by_role('alert')
                        expect(notice).to_contain_text('VIPTV needs a newer browser.')
                        expect(notice).to_contain_text('iOS 18.2')
                        expect(page.get_by_role('button')).to_have_count(0)
                        page.wait_for_timeout(500)
                        assert not pending, 'the app bundle loaded on an unsupported engine'
                        assert page.locator('#viptv-startup').evaluate("e => getComputedStyle(e).backgroundColor") == 'rgb(11, 11, 12)'
                        print('PASS unsupported-wasm')
                        continue
                    if outcome == 'nested-route':
                        page.wait_for_function('document.getElementById("viptv-app-script") !== null')
                        page.wait_for_timeout(200)
                        assert pending and pending[0].request.url == origin + '/composeApp.js', pending and pending[0].request.url
                        assert page.evaluate("document.querySelector('link[rel=manifest]').href") == origin + '/site.webmanifest'
                        assert page.evaluate("getComputedStyle(document.documentElement).colorScheme") == 'dark'
                        print('PASS nested-route')
                        continue
                    if outcome == 'no-webgl2':
                        expect(page.locator('html')).to_have_class('no-webgl2')
                        expect(page.locator('#viptv-startup')).to_be_hidden()
                        pending.pop().fulfill(status=200, content_type='text/javascript', body=
                            "document.getElementById('viptv-ui-layer').textContent = 'This browser requires WebGL2';")
                        expect(page.locator('#viptv-ui-layer')).to_contain_text('requires WebGL2')
                        assert page.locator('#viptv-ui-layer').evaluate("e => getComputedStyle(e).color") == 'rgb(218, 216, 211)'
                        print('PASS no-webgl2')
                        continue
                    startup = page.get_by_role('status', name='Starting VIPTV')
                    expect(startup).to_be_visible()
                    expect(startup).to_contain_text('Getting VIPTV ready…')
                    page.evaluate("document.querySelector('#viptv-ui-layer').appendChild(document.createElement('canvas'))")
                    expect(startup).to_be_visible()
                    route = pending.pop()
                    if outcome == 'script-error':
                        route.abort()
                    else:
                        body = 'Promise.reject(new Error("fixture initialization failed"))' if outcome == 'initialization-error' else ''
                        route.fulfill(status=200, content_type='text/javascript', body=body)
                    if outcome == 'ready':
                        expect(startup).to_be_visible()
                        page.evaluate("window.dispatchEvent(new Event('viptv-first-frame'))")
                        expect(page.locator('#viptv-startup')).to_be_hidden()
                        page.evaluate('Promise.reject(new Error("fixture after first frame")); void 0')
                        page.evaluate('setTimeout(() => { throw new Error("fixture handler error") }); void 0')
                        page.wait_for_timeout(200)
                        expect(page.locator('#viptv-startup')).to_be_hidden()
                    elif outcome in ('runtime-trap', 'context-lost'):
                        page.evaluate("window.dispatchEvent(new Event('viptv-first-frame'))")
                        expect(page.locator('#viptv-startup')).to_be_hidden()
                        if outcome == 'runtime-trap':
                            page.evaluate('setTimeout(() => { throw new WebAssembly.RuntimeError("unreachable") }); void 0')
                        else:
                            page.evaluate("""() => {
                                const canvas = document.createElement('canvas');
                                document.body.appendChild(canvas);
                                canvas.getContext('webgl2').getExtension('WEBGL_lose_context').loseContext();
                            }""")
                        expect(page.get_by_role('alert')).to_contain_text('VIPTV stopped responding.')
                        expect(page.get_by_role('button', name='Reload')).to_be_visible()
                    else:
                        expect(page.get_by_role('alert')).to_contain_text('VIPTV could not start.')
                        retry = page.get_by_role('button', name='Try again')
                        expect(retry).to_be_visible()
                        with page.expect_navigation(wait_until='commit'):
                            retry.click()
                        expect(page.get_by_role('status', name='Starting VIPTV')).to_be_visible()
                    print(f'PASS {outcome}')
                finally:
                    for route in pending:
                        route.abort()
                    context.close()
            if args.bundle:
                bundle_server = static_server(args.bundle.resolve(), Path(temporary))
                context = browser.new_context(ignore_https_errors=True)
                page = context.new_page()
                pending = []
                page.add_init_script("window.addEventListener('viptv-first-frame', () => { window.__viptvFirstFrame = true; });")
                page.route('**/composeApp.js', lambda route: pending.append(route))
                try:
                    page.goto(f'https://127.0.0.1:{bundle_server.server_port}', wait_until='commit')
                    expect(page.get_by_role('status', name='Starting VIPTV')).to_be_visible()
                    assert page.evaluate('window.__viptvFirstFrame === undefined')
                    pending.pop().continue_()
                    page.wait_for_function('window.__viptvFirstFrame === true', timeout=60000)
                    expect(page.locator('#viptv-ui-layer canvas')).to_have_count(1)
                    expect(page.locator('#viptv-startup')).to_be_hidden()
                    print('PASS actual-bundle-first-frame')
                finally:
                    for route in pending:
                        route.abort()
                    context.close()
                    bundle_server.shutdown()
                bundle_server.check_errors()
        finally:
            browser.close()
            server.shutdown()
        server.check_errors()


if __name__ == '__main__':
    main()
