import ctypes
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
spec = importlib.util.spec_from_file_location("linux_desktop_check", ROOT / "tools/linux_desktop_check.py")
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

HAVE_TOOLCHAIN = bool(shutil.which("gcc") and shutil.which("objdump") and shutil.which("readelf"))


def compile_library(directory: Path, name: str, source: str, march: str) -> Path:
    source_dir = directory.parent / "sources"
    source_dir.mkdir(exist_ok=True)
    source_file = source_dir / f"{name}.c"
    source_file.write_text(source)
    output = directory / name
    subprocess.run(
        ["gcc", "-O2", f"-march={march}", "-shared", "-fPIC", str(source_file), "-o", str(output)],
        check=True,
    )
    return output


def manifest_for(runtime: Path) -> dict:
    files = {}
    for path in sorted(runtime.iterdir()):
        if path.name == "manifest.json" or not path.is_file():
            continue
        files[path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
    return {
        "library": "libmpv.so.2",
        "abi_major": 2,
        "platform": "linux-x86-64",
        "files": files,
    }


@unittest.skipUnless(HAVE_TOOLCHAIN, "gcc, binutils and readelf are required")
class LinuxDesktopCheckTest(unittest.TestCase):
    def baseline_library(self, directory: Path, name: str = "libmpv.so.2") -> Path:
        return compile_library(directory, name, "int viptv_baseline(int a, int b) { return a + b; }\n", "x86-64")

    def v3_library(self, directory: Path, name: str = "libmpv.so.2") -> Path:
        source = (
            "#include <immintrin.h>\n"
            "void viptv_v3(unsigned char *out, const unsigned char *a, const unsigned char *b) {\n"
            "    for (int i = 0; i < 32; i++)\n"
            "        _mm256_storeu_si256((__m256i *)(out + i * 32),\n"
            "            _mm256_add_epi8(_mm256_loadu_si256((const __m256i *)(a + i * 32)),\n"
            "                            _mm256_loadu_si256((const __m256i *)(b + i * 32))));\n"
            "}\n"
        )
        return compile_library(directory, name, source, "x86-64-v3")

    def test_baseline_runtime_passes_the_policy(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory)
            self.baseline_library(runtime)
            (runtime / "NOTICE.txt").write_text("notice\n")
            manifest = manifest_for(runtime)
            (runtime / "manifest.json").write_text(json.dumps(manifest))
            self.assertEqual([], check.check_mpv_runtime(runtime, manifest))

    def test_v3_instructions_and_checksum_mismatch_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory)
            self.v3_library(runtime)
            manifest = manifest_for(runtime)
            (runtime / "manifest.json").write_text(json.dumps(manifest))
            issues = check.check_mpv_runtime(runtime, manifest)
            self.assertTrue(any("x86-64-v3 instructions" in issue for issue in issues), issues)
            (runtime / "libmpv.so.2").write_bytes(b"tampered")
            issues = check.check_mpv_runtime(runtime, manifest)
            self.assertTrue(any("checksum mismatch" in issue for issue in issues), issues)

    def test_only_runtime_dispatched_libraries_may_contain_v3_instructions(self):
        for name, allowed in (
            ("libviptv-avcodec.so.62", True), ("libviptv-avformat.so.62", False), ("libviptv-placebo.so.351", False),
        ):
            with self.subTest(name), tempfile.TemporaryDirectory() as directory:
                runtime = Path(directory) / "runtime"
                runtime.mkdir()
                self.baseline_library(runtime)
                self.v3_library(runtime, name)
                issues = check.check_mpv_runtime(runtime, manifest_for(runtime))
                self.assertEqual(allowed, not issues, issues)

    def test_unbundled_library_outside_the_host_set_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory) / "runtime"
            runtime.mkdir()
            self.baseline_library(runtime)
            pulse = compile_library(Path(directory), "libpulse.so.0", "int pulse(void) { return 0; }\n", "x86-64")
            subprocess.run(["gcc", "-shared", "-fPIC", "-Wl,--no-as-needed", "-Wl,-soname,libmpv.so.2", str(pulse),
                            "-o", str(runtime / "libmpv.so.2")], check=True)
            issues = check.check_mpv_runtime(runtime, manifest_for(runtime))
            self.assertTrue(any("libpulse.so.0, which is neither bundled" in issue for issue in issues), issues)

    def test_bundled_library_with_a_name_the_host_uses_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory) / "runtime"
            runtime.mkdir()
            self.baseline_library(runtime)
            self.baseline_library(runtime, "libz.so.1")
            subprocess.run(["gcc", "-shared", "-Wl,-soname,libglib-2.0.so.0",
                            "-o", str(runtime / "libviptv-glib-2.0.so.0")], check=True)
            issues = check.check_mpv_runtime(runtime, manifest_for(runtime))
            self.assertTrue(any("libz.so.1: keeps a name" in issue for issue in issues), issues)
            self.assertTrue(any("declares the soname libglib-2.0.so.0" in issue for issue in issues), issues)

    def test_forbidden_host_library_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory)
            self.baseline_library(runtime)
            self.baseline_library(runtime, "libviptv-c.so.6")
            manifest = manifest_for(runtime)
            (runtime / "manifest.json").write_text(json.dumps(manifest))
            issues = check.check_mpv_runtime(runtime, manifest)
            self.assertTrue(any("bundles host library libc.so.6" in issue for issue in issues), issues)

    def test_glibc_floor_and_baseline_notes(self):
        self.assertEqual([], check.floor_issues("lib", {"libc.so.6": ["GLIBC_2.31"]}, {"GLIBC": (2, 31)}))
        issues = check.floor_issues("lib", {"libc.so.6": ["GLIBC_2.43"]}, {"GLIBC": (2, 31)})
        self.assertTrue(any("GLIBC_2.43" in issue for issue in issues), issues)
        entry = {
            "class": "ELF64", "machine": "Advanced Micro Devices X86-64",
            "isa_needed": ["x86-64-v3"], "feature_needed": [], "architecture_variant": [],
        }
        issues = check.baseline_issues("lib", entry)
        self.assertTrue(any("x86-64-v3" in issue for issue in issues), issues)
        wrong_arch = dict(entry, machine="AArch64", isa_needed=[])
        issues = check.baseline_issues("lib", wrong_arch)
        self.assertTrue(any("missing x86-64 baseline" in issue for issue in issues), issues)
        variant = dict(entry, isa_needed=[], architecture_variant=["amd64v3"])
        issues = check.baseline_issues("lib", variant)
        self.assertTrue(any("amd64v3" in issue for issue in issues), issues)

    @unittest.skipUnless(shutil.which("jar"), "requires a JDK")
    def test_native_engine_strips_only_the_staging_copy_and_keeps_exports(self):
        from stage_linux_engine import stage
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / "nativeResources/linux-x86-64"
            source.mkdir(parents=True)
            original = compile_library(source, "libviptv_core.so", "int engine(void) {return 42;}", "x86-64")
            before = original.read_bytes()
            resource = "linux-x86-64/libviptv_core.so"
            archive = root / "native-image-input/viptv.jar"
            archive.parent.mkdir()
            with zipfile.ZipFile(archive, "w") as app:
                app.writestr(resource, before)
                app.writestr("other", b"unchanged")
            stage(archive, "jar")
            staged = archive.read_bytes()
            stage(archive, "jar")
            self.assertEqual(staged, archive.read_bytes())
            self.assertEqual(before, original.read_bytes())
            with zipfile.ZipFile(archive) as app:
                self.assertEqual(b"unchanged", app.read("other"))
                release = Path(app.extract(resource, root / "release"))
            self.assertLess(release.stat().st_size, len(before))
            self.assertEqual(42, ctypes.CDLL(str(release)).engine())

    def test_packaged_image_accepts_baseline_and_rejects_v3_mpv(self):
        with tempfile.TemporaryDirectory() as directory:
            for name, builder in (("good", self.baseline_library), ("bad", self.v3_library)):
                image = Path(directory) / name
                image.mkdir()
                runtime = Path(directory) / f"{name}-runtime"
                runtime.mkdir()
                builder(runtime)
                manifest = manifest_for(runtime)
                runtime_jar = image / "composeApp-desktop.jar"
                with zipfile.ZipFile(runtime_jar, "w") as archive:
                    archive.writestr("mpv-runtime/linux-x86-64/manifest.json", json.dumps(manifest))
                    for filename in manifest["files"]:
                        archive.write(runtime / filename, f"mpv-runtime/linux-x86-64/{filename}")
                issues = check.check_linux_image(image)
                if name == "good":
                    self.assertEqual([], issues)
                else:
                    self.assertTrue(any("x86-64-v3 instructions" in issue for issue in issues), issues)


if __name__ == "__main__":
    unittest.main()
