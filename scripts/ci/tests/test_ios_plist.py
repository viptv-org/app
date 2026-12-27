import importlib.util
from pathlib import Path
import json
import os
import re
import subprocess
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
        self.assertEqual(['audio'], info['UIBackgroundModes'])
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

    def test_the_accent_colour_name_names_a_colour_set(self):
        info = self.write(qa=True)
        self.assertEqual('AccentColor', info['NSAccentColorName'])
        catalog = ROOT / 'iosApp/Assets.xcassets' / f"{info['NSAccentColorName']}.colorset/Contents.json"
        self.assertTrue(catalog.exists())
        self.assertIn('NSAccentColorName', ' '.join(self.problems(plist.without(info, ('NSAccentColorName',)), qa=True)))
        wrong = self.write(qa=True)
        wrong['NSAccentColorName'] = 'Missing'
        self.assertIn('NSAccentColorName', ' '.join(self.problems(wrong, qa=True)))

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

    def test_the_simulator_job_captures_the_keyboard_open_sign_in(self):
        screenshot = (ROOT / 'scripts/ci/ios-simulator-screenshot.sh').read_text()
        self.assertIn('ConnectHardwareKeyboard -bool NO', screenshot)
        self.assertIn('DidShowContinuousPathIntroduction -bool true', screenshot)
        self.assertIn('VIPTV_IOS_SCREENSHOT=keyboard', screenshot)
        self.assertIn('$base-keyboard.png', screenshot)

    def test_the_ipad_capture_runs_only_when_the_ios_shell_changed(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertIn("if: steps.ios_shell.outputs.ios == 'true'", workflow)
        gating = workflow.split('id: ios_shell')[1].split('Launch simulator app')[0]
        self.assertIn('bash scripts/ci/ios-shell-changed.sh "$EVENT"', gating)
        self.assertIn('EVENT: ${{ github.event_name }}', gating)
        self.assertNotIn('git fetch', gating)


class IosShellChangedTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = Path(directory.name)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.email', 'test@example.invalid')
        self.git('config', 'user.name', 'Test')
        self.commit('README.md', 'base\n')

    def git(self, *args):
        result = subprocess.run(['git', *args], cwd=self.repo, capture_output=True, text=True)
        self.assertEqual(0, result.returncode, f'git {" ".join(args)}: {result.stderr}')
        return result.stdout.strip()

    def commit(self, path, text):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)
        self.git('add', path)
        self.git('commit', '-q', '-m', f'touch {path}')

    def merge_ref(self, path):
        branch = f'feature{len(self.git('branch', '--list', 'feature*').splitlines())}'
        self.git('checkout', '-q', '-b', branch, 'main')
        self.commit(path, 'feature\n')
        self.git('checkout', '-q', '-b', f'pr-{branch}', 'main')
        self.git('merge', '-q', '--no-ff', branch, '-m', 'merge feature')
        return f'pr-{branch}'

    def runs(self, event='pull_request'):
        return subprocess.run(['bash', str(ROOT / 'scripts/ci/ios-shell-changed.sh'), event],
                              cwd=self.repo).returncode == 0

    def test_a_merge_that_touches_the_ios_shell_runs_the_ipad_capture(self):
        self.merge_ref('iosApp/Info.plist')
        self.assertTrue(self.runs())

    def test_a_merge_that_touches_ios_source_runs_the_ipad_capture(self):
        self.merge_ref('composeApp/src/iosMain/kotlin/org/viptv/app/MainViewController.kt')
        self.assertTrue(self.runs())

    def test_a_merge_that_touches_nothing_of_the_ios_shell_skips_it(self):
        self.merge_ref('docs/NOTES.md')
        self.assertFalse(self.runs())

    def test_the_decision_survives_the_base_moving_on_after_the_merge_ref(self):
        for path, runs in (('docs/NOTES.md', False), ('iosApp/Info.plist', True)):
            with self.subTest(path=path):
                pr = self.merge_ref(path)
                self.git('checkout', '-q', 'main')
                self.commit('base-only.txt', f'later on the base for {path}\n')
                self.git('checkout', '-q', pr)
                self.assertEqual(runs, self.runs())

    def test_a_dispatch_always_runs_it(self):
        self.merge_ref('docs/NOTES.md')
        self.assertTrue(self.runs('workflow_dispatch'))

    def test_a_head_without_a_parent_runs_it(self):
        repo = Path(tempfile.mkdtemp())
        self.addCleanup(lambda: subprocess.run(['rm', '-rf', str(repo)]))
        for args in (('init', '-q', '-b', 'main'), ('config', 'user.email', 'test@example.invalid'),
                     ('config', 'user.name', 'Test')):
            subprocess.run(['git', *args], cwd=repo, check=True, capture_output=True)
        (repo / 'README.md').write_text('root\n')
        subprocess.run(['git', 'add', 'README.md'], cwd=repo, check=True, capture_output=True)
        subprocess.run(['git', 'commit', '-q', '-m', 'root'], cwd=repo, check=True, capture_output=True)
        result = subprocess.run(['bash', str(ROOT / 'scripts/ci/ios-shell-changed.sh'), 'push'], cwd=repo)
        self.assertEqual(0, result.returncode)


if __name__ == '__main__':
    unittest.main()
