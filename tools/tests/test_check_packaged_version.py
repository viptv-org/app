import contextlib
import importlib.util
import io
from pathlib import Path
import plistlib
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location('check_packaged_version', Path(__file__).parents[1] / 'check_packaged_version.py')
version = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(version)

COMMITS = 3
CONFIGS = {'.deb': 'VIPTV/lib/app', '.msi': 'VIPTV/app', '.dmg': 'VIPTV.app/Contents/app'}


def git(root, *arguments):
    identity = ['-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false']
    return subprocess.run(['git', *identity, *arguments], cwd=root, check=True, capture_output=True, text=True).stdout.strip()


class PackagedVersionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.repository = self.directory / 'repository'
        self.repository.mkdir()
        git(self.repository, 'init', '--quiet')
        for number in range(COMMITS):
            git(self.repository, 'commit', '--quiet', '--allow-empty', '-m', str(number))
        self.sha = git(self.repository, 'rev-parse', '--short=7', 'HEAD')
        self.build = self.directory / 'main'

    def desktop(self, kind, count=COMMITS, sha=None, newline='\n', installer_count=None, bundle_count=None):
        config = self.build / 'app' / CONFIGS[kind] / 'VIPTV.cfg'
        config.parent.mkdir(parents=True, exist_ok=True)
        lines = ['[JavaOptions]', f'java-options=-Dviptv.version.code={1000 + count}',
                 f'java-options=-Dviptv.version.name=0.1.{count}+{sha or self.sha}', 'java-options=-Dother=1', '']
        config.write_bytes(newline.join(lines).encode())
        if kind == '.dmg':
            bundled = f'1.0.{count if bundle_count is None else bundle_count}'
            (config.parents[1] / 'Info.plist').write_bytes(plistlib.dumps({'CFBundleVersion': bundled, 'CFBundleShortVersionString': bundled}))
        folder = self.build / kind[1:]
        folder.mkdir(exist_ok=True)
        (folder / 'jpackage.log').write_text('')
        (folder / version.INSTALLERS[kind].format(count if installer_count is None else installer_count)).write_text('')

    def web(self, name):
        self.build.mkdir()
        (self.build / 'index.html').write_text(f'<head><meta name="viptv-version" content="{name}"></head>')

    def check(self, root=None):
        return version.check(self.build, root or self.repository)

    def test_a_build_with_the_version_of_its_commit_passes_on_every_platform(self):
        for kind, newline, fields in (('.deb', '\n', 3), ('.msi', '\r\n', 3), ('.dmg', '\n', 5)):
            with self.subTest(kind):
                self.build = self.directory / kind[1:]
                self.desktop(kind, newline=newline)
                self.assertEqual(fields, len(self.check()))

    def test_a_build_that_counted_one_commit_fails_on_every_platform(self):
        for kind in CONFIGS:
            with self.subTest(kind):
                self.build = self.directory / kind[1:]
                self.desktop(kind, count=1)
                with self.assertRaisesRegex(ValueError, 'viptv.version.code is 1001, expected 1003'):
                    self.check()

    def test_each_field_is_compared(self):
        for wrong, message in ((dict(sha='0000000'), r'viptv\.version\.name is 0\.1\.3\+0000000'),
                               (dict(installer_count=1), r'installer is VIPTV-1\.0\.1\.dmg, expected VIPTV-1\.0\.3\.dmg'),
                               (dict(bundle_count=1), r'CFBundleVersion is 1\.0\.1, expected 1\.0\.3')):
            with self.subTest(wrong):
                self.build = self.directory / next(iter(wrong))
                self.desktop('.dmg', **wrong)
                with self.assertRaisesRegex(ValueError, message):
                    self.check()

    def test_a_build_without_a_version_or_with_two_installers_fails(self):
        self.desktop('.msi')
        config = next(self.build.rglob('VIPTV.cfg'))
        written = config.read_bytes()
        config.write_text('[JavaOptions]\n')
        with self.assertRaisesRegex(ValueError, 'viptv.version.code is None'):
            self.check()
        config.write_bytes(written)
        (self.build / 'msi/VIPTV-0.1.1.msi').write_text('')
        with self.assertRaisesRegex(ValueError, 'Expected one installer .* found 2'):
            self.check()

    def test_the_web_build_carries_the_version_name(self):
        self.web(f'0.1.{COMMITS}+{self.sha}')
        self.assertEqual(1, len(self.check()))
        (self.build / 'index.html').write_text('<head></head>')
        with self.assertRaisesRegex(ValueError, 'viptv-version is None'):
            self.check()

    def test_a_shallow_checkout_cannot_confirm_its_own_wrong_version(self):
        shallow = self.directory / 'shallow'
        git(self.directory, 'clone', '--quiet', '--depth', '1', self.repository.as_uri(), str(shallow))
        self.assertEqual('1', git(shallow, 'rev-list', '--count', 'HEAD'))
        self.desktop('.msi', count=1)
        with self.assertRaisesRegex(ValueError, 'fetch-depth: 0'):
            self.check(shallow)

    def test_the_command_exits_with_the_reason(self):
        self.desktop('.deb', count=1)
        commit = version.commit(self.repository)
        with patch('sys.argv', ['check', str(self.build)]), patch.object(version, 'commit', return_value=commit):
            with self.assertRaisesRegex(SystemExit, 'expected 1003'):
                version.main()
        self.desktop('.deb')
        (self.build / 'deb' / version.INSTALLERS['.deb'].format(1)).unlink()
        printed = io.StringIO()
        with patch('sys.argv', ['check', str(self.build)]), patch.object(version, 'commit', return_value=commit), contextlib.redirect_stdout(printed):
            version.main()
        self.assertIn('viptv.version.code = 1003\n', printed.getvalue())


if __name__ == '__main__':
    unittest.main()
