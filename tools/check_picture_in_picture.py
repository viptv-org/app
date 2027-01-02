"""Move a playing video into the small window and back in the packaged desktop app, and end it there.

Every way to end it has to stop mpv and give up its connection to the video. On Windows the small window is
also dragged and resized with a real mouse. Needs a desktop: hosted Windows runners have one, Linux needs Xvfb.
"""
from ctypes import wintypes
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import argparse
import ctypes
import os
import re
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))

WINDOWS = sys.platform == "win32"
if WINDOWS:
    from check_windows_text_input import MISSING, Screen, mouse, user32

LEFT_DOWN, LEFT_UP, SMALLEST, STEPS = 2, 4, 240, 12
ENDINGS, OPENINGS = ["main", "small", "replaced", "main-again"], 4
# mpv 0.41 can hang for good when it gives up on a PipeWire that is not running, as on a hosted runner.
WITHOUT_PIPEWIRE = {} if WINDOWS else {"SPA_PLUGIN_DIR": os.devnull}
ENDED = re.compile(r"^ended=(\S+)", re.MULTILINE)
HAND_OVER = re.compile(r"^hand-over=(\S+) .*?largest_gap_ms=(\d+)", re.MULTILINE)


class Clip(BaseHTTPRequestHandler):
    """Sends the start of the video at once and the rest slowly, so a player that is still there keeps its connection."""
    video, opened, connected = b"", 0, 0
    lock = threading.Lock()

    @classmethod
    def count(cls, opened, connected):
        with cls.lock:
            cls.opened += opened
            cls.connected += connected

    def do_GET(self):
        asks = self.path == "/connections"
        body = str(Clip.connected).encode() if asks else Clip.video
        if not asks:
            Clip.count(1, 1)
        try:
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            sent, step = len(body) if asks else len(body) // 4, max(1, len(body) // 1000)
            self.wfile.write(body[:sent])
            while sent < len(body):
                time.sleep(.05)
                self.wfile.write(body[sent:sent + step])
                sent += step
        except OSError:
            pass
        finally:
            if not asks:
                Clip.count(0, -1)

    def log_message(self, *_):
        pass


def small_window():
    found = []

    @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    def visit(handle, _):
        title, rect = ctypes.create_unicode_buffer(64), wintypes.RECT()
        user32.GetWindowTextW(wintypes.HWND(handle), title, 64)
        if title.value.startswith("Picture in picture") and user32.IsWindowVisible(wintypes.HWND(handle)):
            user32.GetWindowRect(wintypes.HWND(handle), ctypes.byref(rect))
            found.append((rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top))
        return True

    user32.EnumWindows(visit, 0)
    return found[0] if found else None


def drag(x, y, dx, dy):
    user32.SetCursorPos(x, y)
    time.sleep(.2)
    mouse(LEFT_DOWN)
    for step in range(1, STEPS + 1):
        user32.SetCursorPos(x + dx * step // STEPS, y + dy * step // STEPS)
        time.sleep(.02)
    time.sleep(.1)
    mouse(LEFT_UP)
    time.sleep(.3)
    return small_window()


def near(found, expected):
    return found is not None and all(abs(one - two) <= 2 for one, two in zip(found, expected))


def check_mouse(shots):
    problems = []

    def expect(name, found, expected):
        print(f"{name}: {found}, expected {expected}", flush=True)
        if not near(found, expected):
            problems.append(f"{name} gave {found}, expected {expected}")
        Screen().save(shots / f"{name.replace(' ', '-')}.png")

    x, y, width, height = small_window()
    user32.SetCursorPos(x + width // 2, y + height // 2)
    time.sleep(.6)
    Screen().save(shots / "controls.png")
    expect("drag the top", drag(x + width // 3, y + 20, -200, -150), (x - 200, y - 150, width, height))
    x, y, width, height = small_window()
    wider = width + 100
    taller = round(wider * height / width)
    found = drag(x + 2, y + height // 2, -100, 0)
    expect("drag the left edge", found and (found[0], found[2], found[3]), (x - 100, wider, taller))
    x, y, width, height = small_window()
    expect("shrink from a corner", drag(x + width - 4, y + height - 4, -width, -height), (x, y, SMALLEST, round(SMALLEST * height / width)))
    user32.SetCursorPos(0, 0)
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", type=Path, required=True, help="The packaged app's executable")
    parser.add_argument("--ffmpeg", required=True, help="ffmpeg used only to make the test video")
    parser.add_argument("--shots", type=Path, required=True, help="Folder for screenshots and the app's output")
    parser.add_argument("--record", action="store_true", help="Record the Windows screen as well; this slows the app down")
    args = parser.parse_args()
    args.shots.mkdir(parents=True, exist_ok=True)
    if WINDOWS:
        user32.SetProcessDPIAware()
    temporary = Path(tempfile.mkdtemp(prefix="viptv-picture-in-picture-"))
    clip, log = temporary / "clip.mkv", args.shots / "app.log"
    subprocess.run([args.ffmpeg, "-v", "error", "-nostdin", "-y",
                    "-f", "lavfi", "-i", "color=c=0xe0e0e0:s=1280x720:r=60:d=60,drawbox=x='mod(t*300,1180)':y=40:w=100:h=120:t=fill:c=0x202020",
                    "-f", "lavfi", "-i", "sine=frequency=440:duration=60", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", str(clip)], check=True)
    Clip.video = clip.read_bytes()
    server = ThreadingHTTPServer(("127.0.0.1", 0), Clip)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    environment = {**os.environ, **WITHOUT_PIPEWIRE, "LOCALAPPDATA": str(temporary), "HOME": str(temporary), "VIPTV_PIP_SMOKE_TEST": f"http://127.0.0.1:{server.server_port}/{clip.name}",
                   "VIPTV_PIP_SMOKE_REPORT": str(args.shots / "report.txt"), "VIPTV_PIP_SMOKE_HANDS_SECONDS": "9" if WINDOWS else "0"}
    recorder = None
    if args.record:
        recorder = subprocess.Popen([args.ffmpeg, "-v", "error", "-y", "-f", "gdigrab", "-framerate", "60", "-i", "desktop", "-c:v", "libx264",
                                     "-preset", "ultrafast", "-qp", "14", str(args.shots / "screen.mkv")], stdin=subprocess.PIPE)
    with log.open("wb") as output:
        process = subprocess.Popen([str(args.app.resolve())], env=environment, stdout=output, stderr=output)
    report, problems = args.shots / "report.txt", []
    try:
        deadline = time.monotonic() + 90
        while WINDOWS and time.monotonic() < deadline and process.poll() is None and not (report.is_file() and "hands" in report.read_text().splitlines()):
            time.sleep(.1)
        if WINDOWS:
            problems = check_mouse(args.shots) if small_window() else ["the small window did not open"]
        code = process.wait(timeout=90)
    except subprocess.TimeoutExpired:
        code = None
    finally:
        if WINDOWS:
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)], capture_output=True)
        else:
            process.kill()
        if recorder:
            recorder.communicate(b"q", timeout=30)
    told = report.read_text() if report.is_file() else ""
    print(told)
    if code != 0 or "passed" not in told.splitlines():
        problems.append(f"the app ended with {code}")
    if len(HAND_OVER.findall(told)) != 4:
        problems.append("not every move was measured")
    if ENDED.findall(told) != ENDINGS:
        problems.append("not every way to end the video stopped it")
    print(f"the video was opened {Clip.opened} time(s) for {OPENINGS} playbacks")
    if Clip.opened != OPENINGS:
        problems.append("moving the picture opened the video again")
    if WINDOWS:
        problems += sorted(set(MISSING.findall(log.read_text(encoding="utf-8", errors="replace"))))
    for problem in problems:
        print("FAIL:", problem)
    if problems:
        print(log.read_text(encoding="utf-8", errors="replace")[-4000:])
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
