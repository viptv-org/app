import contextlib
import importlib.util
import io
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
ACTION_DIR = ROOT / '.github/actions/robolectric-runtimes'
ACTION = './.github/actions/robolectric-runtimes'
GRADLE_TASK = ':composeApp:testAndroidHostTest'
CACHE_PATH = '~/.m2/repository/org/robolectric'
BRANCH_CACHE_GUARD = "(github.ref == 'refs/heads/edge' || github.ref == 'refs/heads/main')"
BUILD_SCRIPT = 'composeApp/build.gradle.kts'
TEST = 'composeApp/src/androidHostTest/kotlin/A.kt'


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


runtimes = load('runtimes', 'scripts/ci/robolectric-runtimes.py')
cache = load('workflow_cache_saves', 'scripts/ci/tests/test_workflow_cache_saves.py')


class Tree:
    def __init__(self, test):
        self.directory = Path(tempfile.mkdtemp())
        test.addCleanup(shutil.rmtree, self.directory)

    def write(self, name, text):
        path = self.directory / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return self.directory

    def read(self, name):
        return (self.directory / name).read_text()


def build_script(extra='', version='4.17', compile_sdk=37):
    return (
        'android { compileSdk = %d; minSdk = 26 }\n'
        'kotlin {\n'
        '    sourceSets {\n'
        '        getByName("androidHostTest").dependencies {\n'
        '            implementation("org.robolectric:robolectric:%s")\n'
        '        }\n'
        '    }\n'
        '}\n%s' % (compile_sdk, version, extra))


class LevelsTest(unittest.TestCase):
    def test_every_configured_level_and_the_module_default_is_prefetched(self):
        tree = Tree(self)
        tree.write(BUILD_SCRIPT, build_script())
        tree.write(TEST, '@Config(sdk = [26, 36])\nclass A\n')
        tree.write('composeApp/src/androidHostTest/kotlin/B.kt', '@Config(qualifiers = "tv", sdk = 35)\nclass B\n')
        tree.write('composeApp/src/androidHostTest/kotlin/C.kt', '@Config(qualifiers = "w411dp")\nclass C\n')
        tree.write('composeApp/src/desktopTest/kotlin/D.kt', '@Config(sdk = [21])\nclass D\n')
        self.assertEqual([26, 35, 36, 37], runtimes.levels(tree.directory))

    def test_this_repository_prefetches_the_levels_its_host_tests_use(self):
        levels = runtimes.levels(ROOT)
        self.assertEqual(sorted(set(levels)), levels)
        self.assertIn(26, levels)
        self.assertIn(37, levels)

    def test_a_level_that_is_not_a_plain_number_fails_the_key(self):
        for source in ('@Config(sdk = [26, Build.VERSION_CODES.O])\n',
                       '@Config(sdk = Build.VERSION_CODES.O)\n'):
            with self.subTest(source=source):
                tree = Tree(self)
                tree.write(BUILD_SCRIPT, build_script())
                tree.write(TEST, source)
                with self.assertRaises(SystemExit) as failure:
                    runtimes.cache_key('Linux', tree.directory)
                self.assertIn('Build.VERSION_CODES.O', str(failure.exception))
                self.assertIn('API level', str(failure.exception))


class KeyTest(unittest.TestCase):
    def tree(self, extra='', version='4.17', levels='@Config(sdk = [26, 36])\n'):
        tree = Tree(self)
        tree.write(BUILD_SCRIPT, build_script(extra=extra, version=version))
        tree.write(TEST, levels)
        return tree

    def test_the_key_names_the_os_the_robolectric_version_and_the_levels(self):
        tree = self.tree()
        self.assertEqual('robolectric-runtimes-v2-Linux-4.17-26.36.37',
                         runtimes.cache_key('Linux', tree.directory))
        self.assertNotEqual(runtimes.cache_key('Linux', tree.directory),
                            runtimes.cache_key('Windows', tree.directory))

    def test_an_unrelated_build_file_edit_keeps_the_key(self):
        before = self.tree()
        after = self.tree(extra='\n// a comment\nval unrelated = "edit"\n')
        self.assertEqual(runtimes.cache_key('Linux', before.directory),
                         runtimes.cache_key('Linux', after.directory))

    def test_a_new_level_changes_the_key(self):
        before = self.tree()
        after = self.tree(levels='@Config(sdk = [26, 34, 36])\n')
        self.assertNotEqual(runtimes.cache_key('Linux', before.directory),
                            runtimes.cache_key('Linux', after.directory))

    def test_a_robolectric_bump_changes_the_key(self):
        before = self.tree()
        after = self.tree(version='4.18')
        self.assertNotEqual(runtimes.cache_key('Linux', before.directory),
                            runtimes.cache_key('Linux', after.directory))

    def test_a_build_file_without_the_robolectric_line_fails_the_key(self):
        tree = Tree(self)
        tree.write(BUILD_SCRIPT, 'android { compileSdk = 37 }\n')
        tree.write(TEST, '@Config(sdk = [26])\n')
        with self.assertRaises(SystemExit) as failure:
            runtimes.cache_key('Linux', tree.directory)
        self.assertIn('org.robolectric:robolectric', str(failure.exception))

    def test_a_robolectric_version_that_is_not_a_plain_number_fails_the_key(self):
        tree = self.tree(version='${libs.robolectric}')
        with self.assertRaises(SystemExit) as failure:
            runtimes.cache_key('Linux', tree.directory)
        self.assertIn('not a plain version', str(failure.exception))

    def test_the_key_command_prints_the_key_without_running_gradle(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            status = runtimes.main(['key', '--os', 'Linux'])
        self.assertEqual(0, status)
        key = output.getvalue().strip()
        self.assertEqual(runtimes.cache_key('Linux', ROOT), key)
        self.assertTrue(key.startswith('robolectric-runtimes-v2-Linux-4.17-26.28.33.34.35.36.37'))


class PruneTest(unittest.TestCase):
    def test_only_the_runtimes_of_the_current_key_are_kept(self):
        tree = Tree(self)
        group = tree.directory / 'org/robolectric'
        needed = group / 'android-all-instrumented/17-robolectric-1-i7'
        needed.mkdir(parents=True)
        (needed / 'jar-sha512').write_text('keep')
        stale = group / 'android-all-instrumented/16-robolectric-1-i7'
        stale.mkdir(parents=True)
        (stale / 'old').write_text('drop')
        other = group / 'shadowapi/4.16'
        other.mkdir(parents=True)
        logged = []
        runtimes.prune([str(needed / 'jar-sha512')], log=logged.append)
        self.assertTrue((needed / 'jar-sha512').exists())
        self.assertFalse(stale.exists())
        self.assertFalse(other.exists())
        self.assertEqual(3, len(logged))


class Runner:
    def __init__(self, root, statuses, jars=('/m2/org/robolectric/android-all-instrumented/17-robolectric-1-i7/a.jar',)):
        self.root = root
        self.jars = list(jars)
        self.calls = []
        self.timeouts = []
        self.statuses = list(statuses)

    def __call__(self, command, cwd=None, check=False, timeout=None):
        self.calls.append([str(part) for part in command])
        self.timeouts.append(timeout)
        if command[-1].endswith('writeAndroidHostTestRuntimeClasspath'):
            target = Path(cwd) / runtimes.CLASSPATH
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text('/jars/robolectric.jar\n/jars/guava.jar')
            return subprocess.CompletedProcess(command, 0)
        status = self.statuses.pop(0)
        if status == 'timeout':
            raise subprocess.TimeoutExpired(command, timeout)
        if status == 0:
            Path(command[5]).parent.mkdir(parents=True, exist_ok=True)
            Path(command[5]).write_text('\n'.join(self.jars) + '\n')
        return subprocess.CompletedProcess(command, status)

    def fetches(self):
        return [call for call in self.calls if call[-1] != runtimes.WRITE_CLASSPATH]


class FetchTest(unittest.TestCase):
    def tree(self):
        tree = Tree(self)
        tree.write(BUILD_SCRIPT, build_script(compile_sdk=36))
        tree.write(TEST, '@Config(sdk = [26])\nclass A\n')
        tree.write('gradlew', '')
        tree.write('scripts/ci/RobolectricRuntimes.java', '')
        return tree

    def fetch(self, statuses, jars=None):
        tree = self.tree()
        kwargs = {} if jars is None else {'jars': jars}
        run = Runner(tree.directory, statuses, **kwargs)
        slept = []
        status = runtimes.fetch(root=tree.directory, run=run, sleep=slept.append, log=lambda text: None)
        return status, run, slept, tree

    def test_gradle_supplies_the_classpath_and_every_level_is_fetched(self):
        status, run, slept, tree = self.fetch([0])
        self.assertEqual(0, status)
        self.assertTrue(run.calls[0][-1].endswith(runtimes.WRITE_CLASSPATH))
        fetched, = run.fetches()
        self.assertEqual('/jars/robolectric.jar' + os.pathsep + '/jars/guava.jar', fetched[2])
        self.assertEqual([str(tree.directory / 'scripts/ci/RobolectricRuntimes.java'),
                          str(tree.directory / runtimes.RUNTIME_LIST), '26', '36'], fetched[4:])
        self.assertTrue(fetched[0].endswith('java'))
        self.assertEqual([], slept)

    def test_a_refused_download_is_retried_with_a_growing_backoff(self):
        status, run, slept, _ = self.fetch([1, 1, 0])
        self.assertEqual(0, status)
        self.assertEqual(3, len(run.fetches()))
        self.assertEqual([20, 40], slept)

    def test_a_refused_attempt_moves_to_the_other_repository(self):
        _, run, _, _ = self.fetch([1, 1, 0])
        central, mirror = runtimes.REPOSITORIES
        self.assertEqual([f'-Drobolectric.dependency.repo.url={url}' for url in (central, mirror, central)],
                         [call[3] for call in run.fetches()])

    def test_a_download_that_never_returns_is_a_failed_attempt(self):
        status, run, slept, _ = self.fetch(['timeout', 0])
        self.assertEqual(0, status)
        self.assertEqual([20], slept)
        self.assertEqual([600, 600], run.timeouts[1:])

    def test_every_refused_attempt_fails_the_step(self):
        status, run, slept, _ = self.fetch([1, 1, 1])
        self.assertEqual(1, status)
        self.assertEqual(3, len(run.fetches()))
        self.assertEqual([20, 40], slept)

    def test_only_a_pruning_fetch_removes_the_runtimes_of_another_key(self):
        tree = self.tree()
        group = tree.directory / 'm2/org/robolectric'
        stale = group / 'android-all-instrumented/16-robolectric-1-i7'
        stale.mkdir(parents=True)
        needed = group / 'android-all-instrumented/17-robolectric-1-i7/a.jar'
        run = Runner(tree.directory, [0, 0], jars=[str(needed)])
        self.assertEqual(0, runtimes.fetch(root=tree.directory, run=run, sleep=lambda s: None, log=lambda text: None))
        self.assertTrue(stale.exists())
        self.assertEqual(0, runtimes.fetch(root=tree.directory, run=run, sleep=lambda s: None, log=lambda text: None,
                                           keep_only_wanted=True))
        self.assertFalse(stale.exists())


class SharedStepTest(unittest.TestCase):
    def host_test_steps(self):
        return [(path.name, step) for path in cache.scanned_files()
                for step in cache.workflow_steps(path.read_text())
                if GRADLE_TASK in str(step.get('run', ''))]

    def test_every_workflow_that_runs_the_host_tests_uses_the_shared_step_first(self):
        covered = {name for name, _ in self.host_test_steps()}
        self.assertIn('app-checks.yml', covered)
        self.assertIn('android-release.yml', covered)
        for name, step in self.host_test_steps():
            steps = cache.workflow_steps((ROOT / '.github/workflows' / name).read_text())
            before = [other for other in steps
                      if other['job'] == step['job'] and other['line'] < step['line']
                      and str(other['uses']).startswith(ACTION)]
            self.assertEqual(1, len(before),
                             f'{name}: {step["job"]} runs the host tests without {ACTION} before them')

    def test_the_shared_step_keys_on_the_os_the_version_and_the_levels(self):
        step = (ACTION_DIR / 'action.yml').read_text()
        self.assertIn(f'path: {CACHE_PATH}', step)
        self.assertIn("python3 scripts/ci/robolectric-runtimes.py key --os '${{ runner.os }}'", step)
        self.assertIn('key: ${{ steps.key.outputs.key }}', step)
        self.assertIn(f'restore-keys: {runtimes.KEY_PREFIX}-${{{{ runner.os }}}}-', step)
        self.assertNotIn('hashFiles', step)
        fetch = step.index('Fetch the Robolectric Android runtimes')
        self.assertIn("if: steps.restore.outputs.cache-hit != 'true'", step[fetch:fetch + 200])
        self.assertIn('python3 scripts/ci/robolectric-runtimes.py fetch --prune', step[fetch:])
        save = step.index('Save the Robolectric Android runtimes')
        self.assertIn(f"if: {BRANCH_CACHE_GUARD} && steps.restore.outputs.cache-hit != 'true'", step[save:])
        self.assertIn('key: ${{ steps.key.outputs.key }}', step[save:])

    def test_the_shared_step_saves_only_on_edge_or_main(self):
        saving = [step for step in cache.workflow_steps((ACTION_DIR / 'action.yml').read_text())
                  if cache.saves_cache(step)]
        self.assertEqual(1, len(saving))
        self.assertFalse(cache.writes_cache_off_edge_and_main(saving[0]))
        self.assertIn((ACTION_DIR / 'action.yml').name,
                      {name for name, _ in cache.WorkflowCacheSaveTest().saving_steps()})


if __name__ == '__main__':
    unittest.main()