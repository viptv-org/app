import contextlib
import importlib.util
import io
import os
from pathlib import Path
import plistlib
import sys
import tempfile
import time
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


FAKE_LAUNCHER = r"""#!/usr/bin/env python3
import os, signal, subprocess, sys, time

def count():
    directory = os.environ['FAKE_COUNT']
    os.makedirs(directory, exist_ok=True)
    fd = os.open(os.path.join(directory, f'{time.time_ns()}-{os.getpid()}'), os.O_WRONLY | os.O_CREAT, 0o644)
    os.close(fd)
    return len(os.listdir(directory))

def write(path, text):
    with open(path, 'w') as handle:
        handle.write(text)

def dump(signum, frame):
    print('Full thread dump from fake JVM', flush=True)
    os._exit(1)

if hasattr(signal, 'SIGQUIT'):
    signal.signal(signal.SIGQUIT, dump)

attempt = count()
mode = os.environ['FAKE_MODE']
print(f'fake app output attempt {attempt}', flush=True)
result = os.environ['FAKE_RESULT']

def spawn_child():
    child_pid = os.environ.get('FAKE_CHILD_PID')
    if child_pid:
        child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
        with open(child_pid, 'a') as handle:
            handle.write(f'{child.pid}\n')
        time.sleep(0.2)

if (mode == 'hang_once' and attempt == 1) or mode == 'hang_always':
    spawn_child()
    print('fake app hanging', flush=True)
    time.sleep(60)
elif mode == 'crash':
    print('fake crash output', file=sys.stderr, flush=True)
    sys.exit(7)
elif mode == 'marker':
    write(result, os.environ['FAKE_EXPECTED'])
    print('pure virtual method called', file=sys.stderr, flush=True)
elif mode == 'wrong':
    write(result, 'wrong-result')
else:
    write(result, os.environ['FAKE_EXPECTED'])
"""


class RunLauncherTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.launcher = self.root / 'fake-launcher'
        self.launcher.write_text(FAKE_LAUNCHER)
        self.launcher.chmod(0o755)
        self.result = self.root / 'result.txt'
        self.count_dir = self.root / 'attempts'
        self.child_pids = self.root / 'children.txt'

    def run_fake(self, mode, expected='verified-local-engine', timeout=3.0, with_child=False):
        env = os.environ.copy()
        env.update({'FAKE_MODE': mode, 'FAKE_RESULT': str(self.result),
                    'FAKE_COUNT': str(self.count_dir), 'FAKE_EXPECTED': expected})
        if with_child:
            env['FAKE_CHILD_PID'] = str(self.child_pids)
        output = io.StringIO()
        error = None
        elapsed = None
        with contextlib.redirect_stdout(output):
            try:
                elapsed = verify_desktop.run_launcher(
                    self.launcher, env, step='engine smoke', timeout=timeout,
                    result_path=self.result, expected_result=expected,
                    failure_message='Packaged launcher/native shutdown failed',
                    result_message='Packaged SQLite/profile diagnostic did not complete',
                    crash_markers=('pure virtual', 'fatal error', 'terminate called'),
                )
            except SystemExit as exc:
                error = str(exc)
        return elapsed, error, output.getvalue()

    def attempts(self):
        return len(list(self.count_dir.iterdir()))

    def test_timeout_once_passes_with_warning(self):
        elapsed, error, output = self.run_fake('hang_once')
        self.assertIsNone(error)
        self.assertIsNotNone(elapsed)
        self.assertEqual(self.attempts(), 2)
        self.assertEqual(self.result.read_text(), 'verified-local-engine')
        self.assertIn('fake app output attempt 1', output)
        self.assertIn('fake app hanging', output)
        self.assertIn('Full thread dump from fake JVM', output)
        self.assertIn('engine smoke', output)
        self.assertIn('timed out after', output)
        self.assertIn('WARNING:', output)
        self.assertIn('retrying once', output)
        self.assertIn('passed on the retry', output)

    @unittest.skipIf(os.name == 'nt', 'process group check uses POSIX signals')
    def test_timeout_twice_fails_and_stops_process_tree(self):
        elapsed, error, output = self.run_fake('hang_always', with_child=True)
        self.assertIsNone(elapsed)
        self.assertIsNotNone(error)
        self.assertEqual(self.attempts(), 2)
        self.assertIn('Full thread dump from fake JVM', output)
        self.assertIn('engine smoke', output)
        self.assertIn('on the retry', error)
        child_pids = [int(line) for line in self.child_pids.read_text().splitlines()]
        self.assertEqual(len(child_pids), 2)
        deadline = time.monotonic() + 3
        for pid in child_pids:
            while self.alive(pid) and time.monotonic() < deadline:
                time.sleep(0.05)
            self.assertFalse(self.alive(pid), f'child process {pid} survived')

    @staticmethod
    def alive(pid):
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            return False
        except PermissionError:
            return True
        stat = Path(f'/proc/{pid}/stat')
        if stat.exists():
            try:
                return stat.read_text().split()[2] != 'Z'
            except OSError:
                return False
        return True

    def test_nonzero_exit_fails_once(self):
        elapsed, error, output = self.run_fake('crash')
        self.assertIsNone(elapsed)
        self.assertIn('exit code 7', output)
        self.assertIn('fake crash output', output)
        self.assertEqual(self.attempts(), 1)
        self.assertNotIn('retrying', output)
        self.assertNotIn('WARNING:', output)

    def test_crash_marker_fails_once(self):
        elapsed, error, output = self.run_fake('marker')
        self.assertIsNone(elapsed)
        self.assertIn('pure virtual method called', output)
        self.assertEqual(self.attempts(), 1)
        self.assertNotIn('WARNING:', output)

    def package_with(self, version, compiler, vendor):
        self.launcher = self.root / 'image/bin/VIPTV'
        self.launcher.parent.mkdir(parents=True)
        self.launcher.write_text(FAKE_LAUNCHER)
        self.launcher.chmod(0o755)
        jvm = self.root / 'image/lib/runtime/lib/server/libjvm.so'
        jvm.parent.mkdir(parents=True)
        jvm.write_bytes(
            b'\x7fELF\0OpenJDK 64-Bit Server VM (%b) for linux-amd64 JRE (%b), built on 2026-11-17T00:00:00Z by "admin" with %b\0%b\0'
            % (version, version, compiler, vendor))

    def test_an_aborting_launcher_names_the_jdk_that_made_it(self):
        self.package_with(b'21.0.13.1+2', b'gcc 16.2.1 20260810', b'Arch Linux')
        _, error, output = self.run_fake('marker')
        self.assertIn('Packaged launcher/native shutdown failed (step engine smoke', error)
        self.assertIn('made with OpenJDK 21.0.13.1+2 (gcc 16.2.1 20260810), which is not Temurin', error)
        self.assertIn('point JAVA_HOME at Temurin 21', error)
        self.assertIn('pure virtual method called', output)

    def test_an_aborting_temurin_launcher_is_not_sent_to_temurin(self):
        self.package_with(b'21.0.13.1+2-LTS', b'gcc 11.3.0', b'Eclipse Adoptium')
        _, error, _ = self.run_fake('marker')
        self.assertIn('made with Temurin 21.0.13.1+2-LTS (gcc 11.3.0)', error)
        self.assertNotIn('JAVA_HOME', error)

    def test_another_crash_does_not_blame_the_jdk(self):
        self.package_with(b'21.0.13.1+2', b'gcc 16.2.1 20260810', b'Arch Linux')
        _, error, _ = self.run_fake('crash')
        self.assertIn('exit 7', error)
        self.assertNotIn('OpenJDK', error)

    def test_wrong_result_fails_once(self):
        elapsed, error, output = self.run_fake('wrong')
        self.assertIsNone(elapsed)
        self.assertIn('wrong-result', self.result.read_text())
        self.assertIn('without the expected result', output)
        self.assertEqual(self.attempts(), 1)
        self.assertNotIn('WARNING:', output)

    def test_success_runs_once(self):
        elapsed, error, output = self.run_fake('success')
        self.assertIsNone(error)
        self.assertIsNotNone(elapsed)
        self.assertEqual(self.attempts(), 1)
        self.assertEqual(self.result.read_text(), 'verified-local-engine')
        self.assertNotIn('WARNING:', output)


if __name__ == '__main__':
    unittest.main()
