"""Type, paste and scroll in the packaged Windows app with real keyboard, clipboard and mouse input.

Opens every option on the sign-in screen of a fresh install, finds its text fields with Tab and reads
each one back through the clipboard. Needs an interactive desktop, which hosted runners have.
"""
from ctypes import wintypes
from pathlib import Path
import argparse
import ctypes
import json
import os
import re
import struct
import subprocess
import sys
import tempfile
import time
import zlib

TYPED, PASTED, EMPTY = "Qa7:/x", "https://pasted.example", "nothing was copied"
ROW_COLOR = (0x22, 0x22, 0x24)
CONTROL, SHIFT, TAB = 0x11, 0x10, 0x09
MISSING = re.compile(r"(?:NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|UnsatisfiedLinkError): [^\n]+")

user32 = ctypes.WinDLL("user32", use_last_error=True)
gdi32 = ctypes.WinDLL("gdi32", use_last_error=True)
for name, result, arguments in (
    ("GetDC", wintypes.HDC, [wintypes.HWND]),
    ("ReleaseDC", ctypes.c_int, [wintypes.HWND, wintypes.HDC]),
    ("GetForegroundWindow", wintypes.HWND, []),
    ("SetForegroundWindow", wintypes.BOOL, [wintypes.HWND]),
    ("SetWindowPos", wintypes.BOOL, [wintypes.HWND, wintypes.HWND] + [ctypes.c_int] * 4 + [wintypes.UINT]),
):
    function = getattr(user32, name)
    function.restype, function.argtypes = result, arguments
gdi32.CreateCompatibleDC.restype, gdi32.CreateCompatibleDC.argtypes = wintypes.HDC, [wintypes.HDC]
gdi32.CreateCompatibleBitmap.restype = wintypes.HBITMAP
gdi32.CreateCompatibleBitmap.argtypes = [wintypes.HDC, ctypes.c_int, ctypes.c_int]
gdi32.SelectObject.restype, gdi32.SelectObject.argtypes = wintypes.HGDIOBJ, [wintypes.HDC, wintypes.HGDIOBJ]
gdi32.BitBlt.argtypes = [wintypes.HDC] + [ctypes.c_int] * 4 + [wintypes.HDC, ctypes.c_int, ctypes.c_int, wintypes.DWORD]
gdi32.GetDIBits.argtypes = [wintypes.HDC, wintypes.HBITMAP, wintypes.UINT, wintypes.UINT, ctypes.c_void_p, ctypes.c_void_p, wintypes.UINT]
gdi32.DeleteObject.argtypes = [wintypes.HGDIOBJ]
gdi32.DeleteDC.argtypes = [wintypes.HDC]



class Screen:
    def __init__(self):
        self.width, self.height = user32.GetSystemMetrics(0), user32.GetSystemMetrics(1)
        screen = user32.GetDC(None)
        memory = gdi32.CreateCompatibleDC(screen)
        bitmap = gdi32.CreateCompatibleBitmap(screen, self.width, self.height)
        previous = gdi32.SelectObject(memory, bitmap)
        gdi32.BitBlt(memory, 0, 0, self.width, self.height, screen, 0, 0, 0x00CC0020)
        gdi32.SelectObject(memory, previous)
        header = ctypes.create_string_buffer(struct.pack("<IiiHHIIiiII", 40, self.width, -self.height, 1, 32, 0, 0, 0, 0, 0, 0) + bytes(16))
        pixels = ctypes.create_string_buffer(self.width * self.height * 4)
        gdi32.GetDIBits(memory, bitmap, 0, self.height, pixels, header, 0)
        gdi32.DeleteObject(bitmap)
        gdi32.DeleteDC(memory)
        user32.ReleaseDC(None, screen)
        self.bgrx = pixels.raw

    def pixel(self, x, y):
        blue, green, red = self.bgrx[(y * self.width + x) * 4:][:3]
        return red, green, blue

    def save(self, path):
        rgb = bytearray(self.width * self.height * 3)
        rgb[0::3], rgb[1::3], rgb[2::3] = self.bgrx[2::4], self.bgrx[1::4], self.bgrx[0::4]
        stride = self.width * 3
        rows = b"".join(b"\0" + rgb[y * stride:(y + 1) * stride] for y in range(self.height))

        def chunk(kind, data):
            return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

        path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", self.width, self.height, 8, 2, 0, 0, 0))
                         + chunk(b"IDAT", zlib.compress(rows, 6)) + chunk(b"IEND", b""))


class Key(ctypes.Structure):
    _fields_ = [("vk", wintypes.WORD), ("scan", wintypes.WORD), ("flags", wintypes.DWORD), ("time", wintypes.DWORD), ("extra", ctypes.c_size_t)]


class Mouse(ctypes.Structure):
    _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("data", wintypes.DWORD), ("flags", wintypes.DWORD), ("time", wintypes.DWORD), ("extra", ctypes.c_size_t)]


class Input(ctypes.Structure):
    class Body(ctypes.Union):
        _fields_ = [("key", Key), ("mouse", Mouse)]
    _fields_ = [("kind", wintypes.DWORD), ("body", Body)]


def send(event):
    assert user32.SendInput(1, ctypes.byref(event), ctypes.sizeof(Input)) == 1, ctypes.get_last_error()


def key(vk, up=False):
    event = Input(kind=1)
    event.body.key = Key(vk, user32.MapVirtualKeyW(vk, 0), 2 if up else 0, 0, 0)
    send(event)


def press(vk, *modifiers):
    for held in modifiers:
        key(held)
    key(vk)
    time.sleep(.01)
    key(vk, up=True)
    for held in reversed(modifiers):
        key(held, up=True)
    time.sleep(.03)


def type_text(text):
    for letter in text:
        code = user32.VkKeyScanW(ctypes.c_wchar(letter))
        press(code & 0xFF, *([SHIFT] if code & 0x100 else []))


def mouse(flags, data=0):
    event = Input(kind=0)
    event.body.mouse = Mouse(0, 0, data & 0xFFFFFFFF, flags, 0, 0)
    send(event)
    time.sleep(.05)


def click(x, y):
    user32.SetCursorPos(x, y)
    time.sleep(.15)
    mouse(2)
    mouse(4)


kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
kernel32.GlobalAlloc.restype, kernel32.GlobalAlloc.argtypes = wintypes.HGLOBAL, [wintypes.UINT, ctypes.c_size_t]
kernel32.GlobalLock.restype, kernel32.GlobalLock.argtypes = ctypes.c_void_p, [wintypes.HGLOBAL]
kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]
user32.GetClipboardData.restype, user32.GetClipboardData.argtypes = wintypes.HANDLE, [wintypes.UINT]
user32.SetClipboardData.restype, user32.SetClipboardData.argtypes = wintypes.HANDLE, [wintypes.UINT, wintypes.HANDLE]


def clipboard(text=None):
    for _ in range(40):
        if user32.OpenClipboard(None):
            break
        time.sleep(.05)
    else:
        return "<clipboard busy>"
    try:
        if text is not None:
            user32.EmptyClipboard()
            data = text.encode("utf-16-le") + b"\0\0"
            block = kernel32.GlobalAlloc(2, len(data))
            ctypes.memmove(kernel32.GlobalLock(block), data, len(data))
            kernel32.GlobalUnlock(block)
            user32.SetClipboardData(13, block)
            return text
        block = user32.GetClipboardData(13)
        if not block:
            return None
        value = ctypes.wstring_at(kernel32.GlobalLock(block))
        kernel32.GlobalUnlock(block)
        return value
    finally:
        user32.CloseClipboard()


def read_field():
    clipboard(EMPTY)
    press(ord("A"), CONTROL)
    press(ord("C"), CONTROL)
    deadline = time.monotonic() + .8
    while time.monotonic() < deadline:
        time.sleep(.05)
        copied = clipboard()
        if copied not in (EMPTY, "<clipboard busy>"):
            return copied
    return None


class App:
    def __init__(self, launcher, log_path):
        self.log_path = log_path
        environment = {name: value for name, value in os.environ.items() if not name.startswith("VIPTV_")}
        environment["LOCALAPPDATA"] = tempfile.mkdtemp(prefix="viptv-text-input-")
        with open(log_path, "wb") as log:
            self.process = subprocess.Popen([str(launcher)], env=environment, stdout=log, stderr=log)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        subprocess.run(["taskkill", "/f", "/t", "/pid", str(self.process.pid)], capture_output=True)
        self.process.wait()

    def window(self):
        found = []

        @ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
        def visit(handle, _):
            kind, title, rect = ctypes.create_unicode_buffer(64), ctypes.create_unicode_buffer(64), wintypes.RECT()
            user32.GetClassNameW(wintypes.HWND(handle), kind, 64)
            user32.GetWindowTextW(wintypes.HWND(handle), title, 64)
            if (kind.value, title.value) == ("SunAwtFrame", "VIPTV") and user32.IsWindowVisible(wintypes.HWND(handle)):
                user32.GetWindowRect(wintypes.HWND(handle), ctypes.byref(rect))
                found.append((handle, rect.left, rect.top, rect.right, rect.bottom))
            return True

        user32.EnumWindows(visit, 0)
        return found[0] if found else None

    def options(self):
        """The middle of each sign-in option, as screen positions from top to bottom."""
        window = self.window()
        if not window:
            return []
        _, left, top, right, bottom = window
        screen = Screen()
        x, rows, start = (left + right) // 2 + 150, [], None
        for y in range(top, min(bottom, screen.height)):
            inside = screen.pixel(x, y) == ROW_COLOR
            if inside and start is None:
                start = y
            elif not inside and start is not None:
                if y - start >= 40:
                    rows.append((x, (start + y) // 2))
                start = None
        return rows

    def wait_for_options(self, seconds=45):
        deadline, seen = time.monotonic() + seconds, None
        while time.monotonic() < deadline and self.process.poll() is None:
            if self.window():
                user32.SetCursorPos(self.window()[1] + 200, self.window()[2] + 15)
            rows = self.options()
            if rows and rows == seen:
                return rows
            seen = rows
            time.sleep(.5)
        return []

    def missing(self):
        return sorted(set(MISSING.findall(self.log_path.read_text(encoding="utf-8", errors="replace"))))


def enter(expected, action):
    """Run action and read the field back; once more if the page was still opening the first time."""
    for _ in range(2):
        action()
        time.sleep(.2)
        found = read_field()
        if found in (expected, None):
            break
    return found


def paste():
    clipboard(PASTED)
    press(ord("A"), CONTROL)
    press(ord("V"), CONTROL)


def check_fields():
    """Tab through the page; return how many fields took typing and paste, and what went wrong."""
    fields, started = 0, time.monotonic()
    while time.monotonic() - started < (30 if fields else 15):
        press(TAB)
        time.sleep(.1)
        if read_field() == PASTED:
            break
        typed = enter(TYPED, lambda: type_text(TYPED))
        if typed is None:
            continue
        if typed != TYPED:
            return fields, f"typing {TYPED!r} gave {typed!r}"
        pasted = enter(PASTED, paste)
        if pasted != PASTED:
            return fields, f"pasting {PASTED!r} gave {pasted!r}"
        fields += 1
    return fields, None if fields else "no text field took typed text"


def check_wheel(app):
    handle, left, top, right, _ = app.window()
    user32.SetWindowPos(handle, None, left, top, right - left, 480, 0x0014)
    time.sleep(1)
    before = app.wait_for_options(10)
    user32.SetCursorPos((left + right) // 2, top + 300)
    time.sleep(.2)
    for _ in range(3):
        mouse(0x0800, -120)
    time.sleep(1)
    user32.SetCursorPos(left + 200, top + 15)
    time.sleep(.5)
    after = app.options()
    return None if before and after and after != before else "the mouse wheel did not scroll the sign-in page"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", type=Path, required=True, help="Folder that holds the packaged VIPTV.exe")
    parser.add_argument("--shots", type=Path, required=True, help="Folder for screenshots and the app's output")
    parser.add_argument("--json-out", type=Path)
    args = parser.parse_args()
    args.shots.mkdir(parents=True, exist_ok=True)
    user32.SetProcessDPIAware()
    launcher, report, problems = args.app.resolve() / "VIPTV.exe", {}, []
    option = count = 0
    while option <= count:
        name = f"option-{option}" if option else "wheel"
        with App(launcher, args.shots / f"{name}.log") as app:
            rows = app.wait_for_options()
            if not rows:
                problem = "no sign-in options on the first screen"
            elif option:
                click(*rows[option - 1])
                report[name], problem = check_fields()
            else:
                count = len(rows)
                problem = check_wheel(app)
            Screen().save(args.shots / f"{name}.png")
            problems += [f"{name}: {text}" for text in [problem, *app.missing()] if text]
        print(f"{name}: {report.get(name, 'checked')}", flush=True)
        option += 1
    print(f"fields that took typing and paste, per sign-in option: {report}")
    for problem in problems:
        print("FAIL:", problem)
    if args.json_out:
        args.json_out.write_text(json.dumps({"fields": report, "problems": problems}, indent=2) + "\n")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
