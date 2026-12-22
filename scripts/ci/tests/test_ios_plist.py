import importlib.util
from pathlib import Path
import json
import re
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


plist = load('ios_plist', 'tools/ios_plist.py')
VERSION = 'code=2589\nname=0.1.1589+b006f28\n'


def hex_component(pair):
    return f'{int(pair, 16) / 255:.3f}'


class InfoPlistTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.version = self.directory / 'build-version.properties'
        self.version.write_text(VERSION)
        self.app = self.directory / 'VIPTVApp.app'
        self.app.mkdir()
        (self.app / 'Assets.car').write_bytes(b'')
        (self.app / 'VIPTVApp').write_bytes(b'')

    def write(self, qa):
        out = self.app / 'Info.plist'
        plist.write(mock.Mock(base=plist.BASE, qa=qa, version_file=self.version, out=out))
        return plist.load(out)

    def problems(self, info, qa=False, short='0.1.1589', build='2589'):
        return plist.problems(info, short, build, qa)

    def test_the_base_plist_carries_the_launch_screen_icon_orientations_and_dark_appearance(self):
        info = self.write(qa=False)
        self.assertEqual([], self.problems(info))
        self.assertEqual('LaunchBackground', info['UILaunchScreen']['UIColorName'])
        self.assertNotIn('NSAppTransportSecurity', info)

    def test_the_launch_background_and_accent_are_the_theme_colours(self):
        theme = ROOT / 'composeApp/src/commonMain/kotlin/org/viptv/app/theme/Theme.kt'
        locals_ = ROOT / 'composeApp/src/commonMain/kotlin/org/viptv/app/theme/DisplayLocals.kt'
        background = re.search(r'val background = Color\(0x[Ff]{2}([0-9A-Fa-f]{6})\)', theme.read_text()).group(1)
        accent = re.search(r'val LocalAccent = staticCompositionLocalOf \{\s*Color\(0x[Ff]{2}([0-9A-Fa-f]{6})\)', locals_.read_text()).group(1)
        for name, rgb in (('LaunchBackground', background), ('AccentColor', accent)):
            with self.subTest(colorset=name):
                catalog = ROOT / 'iosApp/Assets.xcassets' / f'{name}.colorset/Contents.json'
                components = json.loads(catalog.read_text())['colors'][0]['color']['components']
                self.assertEqual({'red': hex_component(rgb[0:2]), 'green': hex_component(rgb[2:4]),
                                  'blue': hex_component(rgb[4:6]), 'alpha': '1.000'}, components)

    def test_a_qa_build_adds_the_local_test_ats_exception_and_a_release_build_does_not(self):
        self.assertIn('viptv.local.test', self.write(qa=True)['NSAppTransportSecurity']['NSExceptionDomains'])
        with_qa = self.write(qa=True)
        self.assertIn('release build', ' '.join(self.problems(with_qa, qa=False)))
        without_qa = self.write(qa=False)
        self.assertIn('QA build', ' '.join(self.problems(without_qa, qa=True)))

    def test_the_version_is_the_git_version_in_apples_three_integer_form(self):
        info = self.write(qa=True)
        self.assertEqual('0.1.1589', info['CFBundleShortVersionString'])
        self.assertEqual('2589', info['CFBundleVersion'])
        self.assertIn('CFBundleShortVersionString', ' '.join(self.problems(info, qa=True, short='1.0')))

    def test_a_version_apple_would_reject_fails(self):
        for name in ('code=1\nname=0.1.1589.7+abc\n', 'code=1\n'):
            with self.subTest(name=name):
                self.version.write_text(name)
                with self.assertRaises(SystemExit):
                    plist.read_version(self.version)

    def test_a_missing_key_fails_the_check(self):
        info = self.write(qa=True)
        pruned = plist.without(info, ('UILaunchScreen', 'UIColorName'))
        self.assertIn('missing UILaunchScreen.UIColorName', ' '.join(self.problems(pruned, qa=True)))
        self.assertIn('missing CFBundleIcons~ipad', ' '.join(self.problems(plist.without(info, ('CFBundleIcons~ipad',)), qa=True)))
        empty_launch = self.write(qa=True)
        empty_launch['UILaunchScreen'] = {}
        self.assertIn('legacy canvas', ' '.join(self.problems(empty_launch, qa=True)))

    def test_the_self_test_proves_every_required_key_fails_the_check(self):
        info = self.write(qa=True)
        for qa in (True, False):
            with self.subTest(qa=qa):
                with mock.patch.object(plist, 'problems', return_value=[]):
                    with self.assertRaises(SystemExit):
                        plist.self_test(info, '0.1.1589', '2589', qa)
                plist.self_test(info if qa else self.write(qa=False), '0.1.1589', '2589', qa)

    def test_a_bundle_without_its_compiled_assets_or_executable_fails_the_check(self):
        self.write(qa=True)
        for name in ('Assets.car', 'VIPTVApp'):
            (self.app / name).unlink()
            args = mock.Mock(plist=self.app / 'Info.plist', version_file=self.version, qa=True, self_test=False)
            with self.assertRaises(SystemExit):
                plist.check(args)
            (self.app / name).write_bytes(b'')


class WorkflowTest(unittest.TestCase):
    def test_the_simulator_job_checks_the_built_plist_and_builds_its_qa_keys(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertIn('bash tools/build_ios_app.sh --qa', workflow)
        self.assertIn('tools/ios_plist.py check iosApp/build/VIPTVApp.app/Info.plist --qa --self-test', workflow)

    def test_the_simulator_job_captures_launch_frames_on_a_phone_and_an_ipad(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertEqual(2, workflow.count('bash scripts/ci/ios-simulator-screenshot.sh iosApp/build/VIPTVApp.app'))
        screenshot = (ROOT / 'scripts/ci/ios-simulator-screenshot.sh').read_text()
        self.assertIn('VIPTV_SIMULATOR_FAMILY', workflow)
        self.assertIn('-launch-%02d.png', screenshot)
        self.assertIn('$base-home.png', screenshot)

    def test_the_ipad_capture_runs_only_when_the_ios_shell_changed(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertIn("if: steps.ios_shell.outputs.ios == 'true'", workflow)
        for path in ('iosApp', 'tools/build_ios_app.sh', 'scripts/ci/ios-simulator-screenshot.sh'):
            self.assertIn(path, workflow.split('id: ios_shell')[1].split('Launch simulator app')[0])


if __name__ == '__main__':
    unittest.main()
