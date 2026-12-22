import contextlib
import importlib.util
import io
import plistlib
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

SPEC = importlib.util.spec_from_file_location("check_macos_min_version", Path(__file__).parents[1] / "check_macos_min_version.py")
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)

ARM64 = 0x0100000c
X86_64 = 0x01000007


def encoded(major, minor=0, patch=0):
    return (major << 16) | (minor << 8) | patch


def thin(cputype, minos, legacy=None, platform=1):
    if legacy is None:
        command = struct.pack("<6I", checker.LC_BUILD_VERSION, 24, platform, minos, encoded(26, 0), 0)
    else:
        command = struct.pack("<4I", checker.LC_VERSION_MIN_MACOSX, 16, minos, encoded(26, 0))
    header = struct.pack("<7I", checker.MH_MAGIC_64, cputype, 0, 2, 1, len(command), 0) + b"\0" * 4
    return header + command


def fat(images):
    entries, body, offset = b"", b"", 8 + 20 * len(images)
    for cputype, image in images:
        entries += struct.pack(">5I", cputype, 0, offset, len(image), 4)
        body += image
        offset += len(image)
    return struct.pack(">2I", checker.FAT_MAGIC, len(images)) + entries + body


def jar(path, entries):
    with zipfile.ZipFile(path, "w") as archive:
        for name, data in entries.items():
            archive.writestr(name, data)


def bundle(root, plist_minimum="13.0"):
    app = root / "VIPTV-Experiment.app"
    (app / "Contents/MacOS").mkdir(parents=True)
    (app / "Contents/app").mkdir(parents=True)
    (app / "Contents/MacOS/VIPTV-Experiment").write_bytes(thin(ARM64, encoded(11, 0)))
    (app / "Contents/Info.plist").write_bytes(plistlib.dumps({"LSMinimumSystemVersion": plist_minimum}))
    return app


def run(app):
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        code = checker.inspect(app)
    return code, output.getvalue()


class MinVersionTest(unittest.TestCase):
    def test_passes_when_every_slice_and_plist_match_the_floor(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            jar(app / "Contents/app/desktop.jar", {
                "mpv-runtime/darwin-aarch64/libmpv.2.dylib": thin(ARM64, encoded(13, 0)),
                "mpv-runtime/darwin-aarch64/libass.9.dylib": fat([(ARM64, thin(ARM64, encoded(13, 0))), (X86_64, thin(X86_64, encoded(13, 0)))]),
                "torrent-runtime/darwin-aarch64/torrent-worker": thin(ARM64, encoded(11, 0), legacy=None),
            })
            code, output = run(app)
            self.assertEqual(code, 0, output)
            self.assertIn("PASS", output)
            self.assertIn("Mach-O slices: 5 in 4 files", output)

    def test_fails_on_any_slice_above_the_floor_including_inside_jars(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            jar(app / "Contents/app/desktop.jar", {
                "mpv-runtime/darwin-aarch64/libmpv.2.dylib": thin(ARM64, encoded(26, 0)),
                "mpv-runtime/darwin-aarch64/libtesseract.5.dylib": thin(ARM64, encoded(26, 7, 2)),
            })
            code, output = run(app)
            self.assertEqual(code, 1)
            self.assertIn("libmpv.2.dylib (arm64): minos 26.0 > 13.0", output)
            self.assertIn("libtesseract.5.dylib (arm64): minos 26.7.2 > 13.0", output)

    def test_fails_on_fat_slice_above_the_floor_and_on_legacy_version(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            (app / "Contents/app/fat.dylib").write_bytes(fat([(ARM64, thin(ARM64, encoded(15, 4))), (X86_64, thin(X86_64, encoded(11, 0)))]))
            (app / "Contents/app/legacy.dylib").write_bytes(thin(ARM64, encoded(10, 13), legacy=encoded(10, 13)))
            code, output = run(app)
            self.assertEqual(code, 1)
            self.assertIn("fat.dylib (arm64): minos 15.4 > 13.0", output)
            self.assertNotIn("legacy.dylib (arm64)", output.split("FAIL")[1])
            self.assertIn("13.0", output)

    def test_fails_when_plist_declares_another_minimum(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory), plist_minimum="10.13")
            code, output = run(app)
            self.assertEqual(code, 1)
            self.assertIn("LSMinimumSystemVersion is '10.13', expected '13.0'", output)

    def test_requires_arm64_except_the_bundled_intel_jna_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            jar(app / "Contents/app/jna-5.17.0.jar", {
                "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib": thin(ARM64, encoded(11, 0)),
                "com/sun/jna/darwin-x86-64/libjnidispatch.jnilib": thin(X86_64, encoded(10, 3)),
            })
            jar(app / "Contents/app/other.jar", {"native/libintel.dylib": thin(X86_64, encoded(11, 0))})
            code, output = run(app)
            self.assertEqual(code, 1)
            self.assertIn("other.jar!native/libintel.dylib: no arm64 slice (x86_64)", output)
            self.assertNotIn("darwin-x86-64", output.split("FAIL")[1])

    def test_ignores_java_class_files_that_share_the_fat_magic(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            jar(app / "Contents/app/classes.jar", {"org/viptv/App.class": b"\xca\xfe\xba\xbe\x00\x00\x00\x3d" + b"\0" * 8})
            code, output = run(app)
            self.assertEqual(code, 0, output)
            self.assertIn("Mach-O slices: 1 in 1 files", output)

    def test_finds_the_single_bundle_in_the_packaging_output(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            self.assertEqual(app, checker.resolve_bundle(Path(directory)))
            (Path(directory) / "Second.app").mkdir()
            with self.assertRaises(SystemExit):
                checker.resolve_bundle(Path(directory))

    def test_reports_slices_that_are_not_macos(self):
        with tempfile.TemporaryDirectory() as directory:
            app = bundle(Path(directory))
            (app / "Contents/app/ios.dylib").write_bytes(thin(ARM64, encoded(13, 0), platform=2))
            code, output = run(app)
            self.assertEqual(code, 1)
            self.assertIn("ios.dylib (arm64): platform 2 is not macOS", output)


if __name__ == "__main__":
    unittest.main()
