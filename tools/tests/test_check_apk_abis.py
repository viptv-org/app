import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

TOOL = Path(__file__).parents[1] / 'check_apk_abis.py'

def apk(path, abis, libraries=('libviptv_core.so', 'libffmpegJNI.so'), extra=()):
    with zipfile.ZipFile(path, 'w') as archive:
        for abi in abis:
            for library in libraries:
                archive.writestr(f'lib/{abi}/{library}', b'so')
        for name in extra:
            archive.writestr(name, b'x')
    return path

class CheckApkAbisTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def run_tool(self, apk_path, abis):
        return subprocess.run([sys.executable, str(TOOL), str(apk_path), abis],
                              capture_output=True, text=True)

    def test_a_split_with_exactly_its_abi_passes(self):
        for abi in ('armeabi-v7a', 'arm64-v8a', 'x86_64'):
            with self.subTest(abi=abi):
                result = self.run_tool(apk(self.root / f'{abi}.apk', [abi]), abi)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(f'only {abi}', result.stdout)

    def test_a_universal_apk_passes_every_shipped_abi(self):
        universal = apk(self.root / 'universal.apk', ['armeabi-v7a', 'arm64-v8a', 'x86_64'])
        result = self.run_tool(universal, 'armeabi-v7a,arm64-v8a,x86_64')
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_another_abi_or_a_second_abi_fails(self):
        split = apk(self.root / 'arm64.apk', ['arm64-v8a'])
        wrong = self.run_tool(split, 'armeabi-v7a')
        self.assertNotEqual(wrong.returncode, 0)
        self.assertIn('packages ABIs', wrong.stderr)
        double = apk(self.root / 'double.apk', ['arm64-v8a', 'x86_64'])
        both = self.run_tool(double, 'arm64-v8a')
        self.assertNotEqual(both.returncode, 0)
        self.assertIn("['arm64-v8a', 'x86_64']", both.stderr)

    def test_a_missing_engine_or_decoder_fails(self):
        for missing in ('libviptv_core.so', 'libffmpegJNI.so'):
            with self.subTest(missing=missing):
                libraries = tuple(name for name in ('libviptv_core.so', 'libffmpegJNI.so') if name != missing)
                split = apk(self.root / f'no-{missing}.apk', ['x86_64'], libraries=libraries)
                result = self.run_tool(split, 'x86_64')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f'lib/x86_64/{missing} is missing', result.stderr)

    def test_an_apk_without_native_libraries_fails(self):
        empty = self.root / 'empty.apk'
        with zipfile.ZipFile(empty, 'w') as archive:
            archive.writestr('AndroidManifest.xml', b'x')
        result = self.run_tool(empty, 'x86_64')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('packages ABIs none', result.stderr)

    def test_no_abi_argument_is_an_error(self):
        universal = apk(self.root / 'universal.apk', ['x86_64'])
        result = self.run_tool(universal, ' , ')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('No ABIs given', result.stderr)

if __name__ == '__main__':
    unittest.main()
