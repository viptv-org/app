import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("macos_packaged_runtime", Path(__file__).parents[1] / "macos_packaged_runtime.py")
runtime = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runtime)


class MacosLicenceTest(unittest.TestCase):
    def manifest(self, license_files):
        return {"components": [{"name": "zvbi", "license_files": license_files}]}

    def test_requires_component_metadata(self):
        self.assertEqual(["manifest has no component licence metadata"], runtime.licence_problems({}, "/missing"))

    def test_rejects_a_component_without_a_licence_text(self):
        with tempfile.TemporaryDirectory() as directory:
            problems = runtime.licence_problems(self.manifest([]), directory)
        self.assertEqual(["component 'zvbi' ships no licence text"], problems)

    def test_rejects_a_missing_licence_file(self):
        with tempfile.TemporaryDirectory() as directory:
            problems = runtime.licence_problems(self.manifest(["zvbi-COPYING.md"]), directory)
        self.assertEqual(["component 'zvbi' licence text zvbi-COPYING.md is missing"], problems)

    def test_accepts_a_shipped_licence_file(self):
        with tempfile.TemporaryDirectory() as directory:
            (Path(directory) / "zvbi-COPYING.md").write_text("licence")
            self.assertEqual([], runtime.licence_problems(self.manifest(["zvbi-COPYING.md"]), directory))


if __name__ == "__main__":
    unittest.main()
