from pathlib import Path
import hashlib
import io
import os
import re
import shutil
import subprocess
import tarfile
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/ci/install-java-macos.sh'
WORKFLOWS = ROOT / '.github/workflows'
JAVA = b'#!/bin/sh\necho "pinned java" >&2\n'


def java_archive():
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode='w:gz') as archive:
        entry = tarfile.TarInfo('jdk-21/Contents/Home/bin/java')
        entry.mode = 0o755
        entry.size = len(JAVA)
        archive.addfile(entry, io.BytesIO(JAVA))
    return data.getvalue()


class InstallJavaMacosTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        self.temp = self.root / 'temp'
        self.temp.mkdir()
        self.calls = self.root / 'calls.txt'
        self.calls.write_text('')
        self.served = self.root / 'served.tar.gz'
        self.served.write_bytes(java_archive())
        self.env_file = self.root / 'env'
        self.path_file = self.root / 'path'
        self.scripts = self.root / 'scripts'
        self.scripts.mkdir()
        shutil.copy(ROOT / 'scripts/ci/retry.sh', self.scripts)
        self.pin(hashlib.sha256(self.served.read_bytes()).hexdigest())
        self.stub('uname', 'echo arm64\n')
        self.stub('curl', self.curl(failures=0))

    def pin(self, digest):
        text, count = re.subn(r'(?m)^sha256=[0-9a-f]{64}$', f'sha256={digest}', SCRIPT.read_text())
        self.assertEqual(1, count)
        (self.scripts / SCRIPT.name).write_text(text)

    def stub(self, name, body):
        path = self.bin / name
        path.write_text('#!/usr/bin/env bash\n' + body)
        path.chmod(0o755)

    def curl(self, failures):
        return (
            f'printf "%s\\n" "${{@: -1}}" >> "{self.calls}"\n'
            f'if (( $(wc -l < "{self.calls}") <= {failures} )); then exit 22; fi\n'
            'while [[ $1 != --output ]]; do shift; done\n'
            f'cp "{self.served}" "$2"\n')

    def run_script(self):
        env = dict(
            os.environ,
            RUNNER_TEMP=str(self.temp),
            GITHUB_ENV=str(self.env_file),
            GITHUB_PATH=str(self.path_file),
            PATH=f'{self.bin}:{os.environ["PATH"]}',
            CI_RETRY_PAUSE='0',
        )
        return subprocess.run(
            ['bash', str(self.scripts / SCRIPT.name)], env=env, text=True, capture_output=True)

    def test_the_pinned_java_becomes_the_java_of_the_job(self):
        result = self.run_script()
        self.assertEqual(0, result.returncode, result.stderr)
        home = Path(self.env_file.read_text().strip().removeprefix('JAVA_HOME='))
        self.assertEqual(JAVA, (home / 'bin/java').read_bytes())
        self.assertEqual(f'{home}/bin\n', self.path_file.read_text())
        self.assertRegex(
            self.calls.read_text(),
            r'^https://github\.com/adoptium/temurin21-binaries/releases/download/jdk-[\d.]+%2B\d+/'
            r'OpenJDK21U-jdk_aarch64_mac_hotspot_[\d.]+_\d+\.tar\.gz\n$')

    def test_a_failed_download_is_tried_again(self):
        self.stub('curl', self.curl(failures=2))
        result = self.run_script()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(3, len(self.calls.read_text().splitlines()))

    def test_a_file_with_another_checksum_is_never_unpacked(self):
        self.pin('0' * 64)
        result = self.run_script()
        self.assertEqual(1, result.returncode)
        self.assertIn('wrong SHA-256', result.stderr)
        self.assertEqual([], list(self.temp.iterdir()))
        self.assertFalse(self.env_file.exists())
        self.assertFalse(self.path_file.exists())

    def test_another_processor_is_refused(self):
        self.stub('uname', 'echo x86_64\n')
        result = self.run_script()
        self.assertEqual(1, result.returncode)
        self.assertEqual('', self.calls.read_text())

    def test_no_macos_job_asks_setup_java_for_a_java(self):
        for path in sorted(WORKFLOWS.glob('*.yml')):
            jobs = re.split(r'(?m)^  (?=[\w-]+:$)', path.read_text().partition('\njobs:\n')[2])
            for job in jobs:
                if 'macos-' not in ''.join(re.findall(r'(?m)^(?:    runs-on|        os): .*$', job)):
                    continue
                with self.subTest(workflow=path.name, job=job.partition(':')[0]):
                    self.assertIn('bash scripts/ci/install-java-macos.sh', job)
                    for step in re.split(r'(?m)^      - ', job):
                        if 'actions/setup-java@' in step:
                            self.assertIn("if: runner.os != 'macOS'", step)


if __name__ == '__main__':
    unittest.main()
