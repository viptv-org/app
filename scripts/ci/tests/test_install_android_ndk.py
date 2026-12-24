from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/ci/install-android-ndk.sh'
VERSION = json.loads((ROOT / 'tools/android-toolchains.json').read_text())['ndk']


class InstallAndroidNdkTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        self.sdk = self.root / 'sdk'
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        self.calls = self.root / 'calls.txt'
        self.calls.write_text('')

    def fake_sdkmanager(self, body):
        stub = self.bin / 'sdkmanager'
        stub.write_text(body)
        stub.chmod(0o755)

    def run_script(self):
        env = dict(
            os.environ,
            ANDROID_HOME=str(self.sdk),
            ANDROID_USER_HOME=str(self.root / '.android'),
            PATH=f'{self.bin}:{os.environ["PATH"]}',
            CI_RETRY_PAUSE='0',
        )
        return subprocess.run(['bash', str(SCRIPT), VERSION], env=env, text=True, capture_output=True)

    def directory(self, version):
        directory = self.sdk / 'ndk' / version
        directory.mkdir(parents=True)
        (directory / 'source.properties').write_text(f'Pkg.Desc = Android NDK\nPkg.Revision = {version}\n')

    def test_a_broken_download_is_removed_and_tried_again(self):
        self.fake_sdkmanager(
            '#!/usr/bin/env bash\n'
            f'printf "%s\\n" "$*" >> "{self.calls}"\n'
            'count=$(wc -l < "' + str(self.calls) + '")\n'
            'dir="$ANDROID_HOME/ndk/' + VERSION + '"\n'
            'temp="$ANDROID_HOME/.temp/PackageOperation/package.zip"\n'
            'if [[ $count == 1 ]]; then\n'
            '  mkdir -p "$dir" "$(dirname "$temp")"\n'
            '  echo partial > "$dir/partial"\n'
            '  echo partial > "$temp"\n'
            '  echo "Error reading Zip content from a SeekableByteChannel." >&2\n'
            '  exit 1\n'
            'fi\n'
            'if [[ -e $dir/partial || -e $temp ]]; then\n'
            '  echo "stale download left behind" >&2\n'
            '  exit 99\n'
            'fi\n'
            'mkdir -p "$dir"\n'
            f'printf "Pkg.Revision = {VERSION}\\n" > "$dir/source.properties"\n')
        result = self.run_script()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual([f'ndk;{VERSION}'] * 2, self.calls.read_text().splitlines())
        self.assertIn('attempt 2 of 3', result.stderr)

    def test_three_failed_attempts_fail_with_a_clear_message(self):
        self.fake_sdkmanager(
            '#!/usr/bin/env bash\n'
            f'printf "%s\\n" "$*" >> "{self.calls}"\n'
            'mkdir -p "$ANDROID_HOME/.temp"\n'
            'echo partial > "$ANDROID_HOME/.temp/partial"\n'
            'exit 1\n')
        result = self.run_script()
        self.assertNotEqual(0, result.returncode)
        self.assertEqual([f'ndk;{VERSION}'] * 3, self.calls.read_text().splitlines())
        self.assertIn(f'Android NDK {VERSION} installation failed after 3 attempts.', result.stderr)

    def test_an_installed_version_is_left_alone(self):
        self.directory(VERSION)
        self.fake_sdkmanager(
            '#!/usr/bin/env bash\n'
            f'printf "%s\\n" "$*" >> "{self.calls}"\n'
            'exit 1\n')
        result = self.run_script()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual('', self.calls.read_text())
        self.assertIn('already installed', result.stdout)


class WorkflowUseTest(unittest.TestCase):
    def test_the_pinned_ndk_install_is_called_from_all_four_places(self):
        expected = {'app-checks.yml': 1, 'android-release.yml': 1, 'android-baseline-profile.yml': 2}
        for workflow in sorted((ROOT / '.github/workflows').glob('*.yml')):
            text = workflow.read_text()
            for line in text.splitlines():
                if re.search(r'\bsdkmanager\b.*\bndk;', line):
                    self.fail(f'{workflow.name} installs the NDK directly: {line.strip()}')
            self.assertEqual(expected.get(workflow.name, 0), text.count('scripts/ci/install-android-ndk.sh'))


if __name__ == '__main__':
    unittest.main()
