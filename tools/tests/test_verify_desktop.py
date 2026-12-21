import importlib.util
from pathlib import Path
import plistlib
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('verify_desktop', Path(__file__).parents[1] / 'verify_desktop.py')
verify_desktop = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(verify_desktop)


class VerifyMacosBundleTest(unittest.TestCase):
    def make_bundle(self, directory, **overrides):
        app = Path(directory) / 'VIPTV.app'
        contents = app / 'Contents'
        (contents / 'app').mkdir(parents=True)
        (contents / 'runtime' / 'Contents').mkdir(parents=True)
        (contents / 'runtime' / 'Contents' / 'Info.plist').write_bytes(plistlib.dumps({'CFBundleName': 'Runtime'}))
        info = dict(verify_desktop.MACOS_PLIST)
        info['NSRequiresAquaSystemAppearance'] = False
        info.update(overrides)
        (contents / 'Info.plist').write_bytes(plistlib.dumps(info))
        options = '\n'.join(f'java-options={option}' for option in verify_desktop.MACOS_LAUNCHER_OPTIONS)
        (contents / 'app' / 'VIPTV.cfg').write_text(f'[Application]\napp.mainclass=org.viptv.app.MainKt\n\n[JavaOptions]\n{options}\n')
        return Path(directory)

    def test_accepts_expected_bundle(self):
        with tempfile.TemporaryDirectory() as directory:
            verify_desktop.verify_macos_bundle(self.make_bundle(directory))

    def test_rejects_wrong_metadata(self):
        for key, value in [('CFBundleName', 'VIPTV-Experiment'), ('CFBundleDisplayName', 'VIPTV-Experiment'),
                           ('CFBundleIdentifier', 'org.viptv.other'), ('LSApplicationCategoryType', 'Unknown'),
                           ('LSMinimumSystemVersion', '10.13'),
                           ('NSLocalNetworkUsageDescription', ''), ('NSRequiresAquaSystemAppearance', True)]:
            with self.subTest(key=key), tempfile.TemporaryDirectory() as directory:
                with self.assertRaises(AssertionError):
                    verify_desktop.verify_macos_bundle(self.make_bundle(directory, **{key: value}))

    def test_rejects_missing_launcher_option(self):
        with tempfile.TemporaryDirectory() as directory:
            image = self.make_bundle(directory)
            cfg = image / 'VIPTV.app' / 'Contents' / 'app' / 'VIPTV.cfg'
            cfg.write_text(cfg.read_text().replace('-Dapple.awt.application.name=VIPTV', '-Dapple.awt.application.name=VIPTV-Experiment'))
            with self.assertRaises(AssertionError):
                verify_desktop.verify_macos_bundle(image)


if __name__ == '__main__':
    unittest.main()
