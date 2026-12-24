import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("verify_mpv_windows_runtime", Path(__file__).parents[1] / "verify_mpv_windows_runtime.py")
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)


def manifest_with(dlls, component=True, owned=None):
    files = {name: "0" * 64 for name in dlls}
    manifest = {"library": "libmpv-2.dll", "abi_major": 2, "platform": "win32-x86-64", "files": files}
    if component:
        manifest["components"] = [{"name": "mpv", "label": "mpv", "version": "0.42.0", "licence": "GPL-2.0-or-later",
                                   "source": "https://github.com/mpv-player/mpv", "license_files": ["mpv-LICENSE"],
                                   "files": list(dlls if owned is None else owned)}]
    return manifest


SHIPPED = ["libmpv-2.dll", "avcodec-63.dll", "avformat-63.dll", "avutil-61.dll", "avfilter-12.dll", "swscale-10.dll",
           "swresample-7.dll", "libass-9.dll", "libplacebo-387.dll", "libzimg-2.dll", "libdav1d.dll",
           "libharfbuzz-0.dll", "libfreetype-6.dll", "libfribidi-0.dll", "libunibreak-6.dll", "libuchardet.dll",
           "libiconv-2.dll", "libxml2-16.dll", "libdovi.dll", "libzvbi-0.dll", "libpng16-16.dll",
           "libintl-8.dll", "zlib1.dll", "libwinpthread-1.dll", "libgcc_s_seh-1.dll", "libstdc++-6.dll"]


class WindowsMpvRuntimeTest(unittest.TestCase):
    def test_accepts_a_decoder_only_runtime(self):
        self.assertEqual([], checker.manifest_problems(manifest_with(SHIPPED), {name: 1 << 20 for name in SHIPPED}))

    def test_rejects_encoders_ocr_and_the_vulkan_loader(self):
        for forbidden in ["libx265-224.dll", "libx264-165.dll", "libSvtAv1Enc-4.dll", "libaom.dll", "librav1e.dll",
                          "libxvid.dll", "libwhisper-1.dll", "ggml-base-1.dll", "libcaca-0.dll", "libsixel-1.dll",
                          "librsvg-2-2.dll", "libcairo-2.dll", "vulkan-1.dll", "libshaderc_shared.dll",
                          "libspirv-cross-c-shared.dll", "libgnutls-30.dll", "lua51.dll", "libopenal-1.dll"]:
            with self.subTest(dll=forbidden):
                problems = checker.manifest_problems(manifest_with(SHIPPED + [forbidden]))
                self.assertTrue(any(forbidden in problem for problem in problems), problems)

    def test_rejects_a_runtime_over_the_dll_or_size_budget(self):
        extra = [f"libfiller-{index}.dll" for index in range(checker.DLL_BUDGET)]
        problems = checker.manifest_problems(manifest_with(SHIPPED + extra))
        self.assertTrue(any("DLLs" in problem for problem in problems), problems)
        problems = checker.manifest_problems(manifest_with(SHIPPED), {name: checker.SIZE_BUDGET for name in SHIPPED})
        self.assertTrue(any("MiB" in problem for problem in problems), problems)

    def test_rejects_a_missing_decoder_library(self):
        problems = checker.manifest_problems(manifest_with([name for name in SHIPPED if name != "libdav1d.dll"]))
        self.assertTrue(any("libdav1d" in problem for problem in problems), problems)

    def test_reports_checksum_and_licence_problems(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory)
            manifest = manifest_with(SHIPPED)
            manifest["components"][0]["license_files"] = ["mpv-LICENSE"]
            (runtime / "manifest.json").write_text(json.dumps(manifest))
            for name in SHIPPED:
                (runtime / name).write_bytes(b"dll")
            problems = checker.inspect(runtime)["problems"]
            self.assertTrue(any("checksum mismatch" in problem for problem in problems), problems)
            self.assertTrue(any("licence text mpv-LICENSE is missing" in problem for problem in problems), problems)

    def test_rejects_a_component_without_a_licence_text(self):
        manifest = manifest_with(SHIPPED)
        manifest["components"][0]["license_files"] = []
        problems = checker.manifest_problems(manifest)
        self.assertTrue(any("ships no licence text" in problem for problem in problems), problems)
        self.assertEqual([], checker.manifest_problems(manifest_with(SHIPPED)))

    def test_rejects_a_dll_with_no_component(self):
        problems = checker.manifest_problems(manifest_with(SHIPPED + ["libstray-1.dll"], owned=SHIPPED))
        self.assertTrue(any("libstray-1.dll belongs to no component" in problem for problem in problems), problems)

    def test_requires_component_licence_metadata(self):
        problems = checker.manifest_problems(manifest_with(SHIPPED, component=False))
        self.assertTrue(any("belongs to no component" in problem for problem in problems), problems)
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory)
            manifest = manifest_with(SHIPPED, component=False)
            (runtime / "manifest.json").write_text(json.dumps(manifest))
            for name in SHIPPED:
                (runtime / name).write_bytes(b"dll")
            problems = checker.inspect(runtime)["problems"]
            self.assertTrue(any("component licence metadata" in problem for problem in problems), problems)


if __name__ == "__main__":
    unittest.main()
