import contextlib
import importlib.util
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location('check_packaged_version', Path(__file__).parents[1] / 'check_packaged_version.py')
version = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(version)

COMMITS = 3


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

    def desktop(self, platform, count=COMMITS, sha=None):
        self.build.mkdir(exist_ok=True)
        version = f'0.1.{count}+{sha or self.sha}'
        lines = ['[JavaOptions]', f'java-options=-Dviptv.version.code={1000 + count}',
                 f'java-options=-Dviptv.version.name={version}', 'java-options=-Dother=1', '']
        newline = '\r\n' if platform == 'windows-x64' else '\n'
        (self.build / 'VIPTV.cfg').write_bytes(newline.join(lines).encode())
        for suffix in (['.msi'] if platform == 'windows-x64' else ['.deb', '.tar.gz']):
            (self.build / f'viptv-desktop-native-{platform}-{version}{suffix}').write_bytes(b'installer')

    def web(self, name):
        self.build.mkdir()
        (self.build / 'index.html').write_text(f'<head><meta name="viptv-version" content="{name}"></head>')

    def check(self, root=None):
        return version.check(self.build, root or self.repository)

    def test_every_native_installer_matches_the_checkout(self):
        for platform in ('windows-x64', 'linux-amd64'):
            with self.subTest(platform):
                self.build = self.directory / platform
                self.desktop(platform)
                self.check()
                (self.build / 'VIPTV-old.msi').write_bytes(b'old distribution')
                with self.assertRaisesRegex(ValueError, 'installers'):
                    self.check()

    def test_a_missing_archive_or_foreign_build_fails(self):
        self.desktop('linux-amd64')
        next(self.build.glob('*.tar.gz')).unlink()
        with self.assertRaisesRegex(ValueError, 'installers'):
            self.check()
        self.desktop('linux-amd64', sha='0000000')
        with self.assertRaisesRegex(ValueError, r'viptv.version.name is 0.1.3\+0000000'):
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
        self.desktop('windows-x64', count=1)
        with self.assertRaisesRegex(ValueError, 'fetch-depth: 0'):
            self.check(shallow)

    def test_the_command_exits_with_the_reason(self):
        self.desktop('linux-amd64', count=1)
        commit = version.commit(self.repository)
        with patch('sys.argv', ['check', str(self.build)]), patch.object(version, 'commit', return_value=commit):
            with self.assertRaisesRegex(SystemExit, 'expected 1003'):
                version.main()
        self.build = self.directory / 'current'
        self.desktop('linux-amd64')
        printed = io.StringIO()
        with patch('sys.argv', ['check', str(self.build)]), patch.object(version, 'commit', return_value=commit), contextlib.redirect_stdout(printed):
            version.main()
        self.assertIn('viptv.version.code = 1003\n', printed.getvalue())


if __name__ == '__main__':
    unittest.main()
