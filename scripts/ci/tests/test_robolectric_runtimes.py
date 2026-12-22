import importlib.util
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


class LevelsTest(unittest.TestCase):
    def test_every_configured_level_and_the_module_default_is_prefetched(self):
        tree = Tree(self)
        tree.write('composeApp/build.gradle.kts', 'android { compileSdk = 37; minSdk = 26 }\n')
        tree.write('composeApp/src/androidHostTest/kotlin/A.kt', '@Config(sdk = [26, 36])\nclass A\n')
        tree.write('composeApp/src/androidHostTest/kotlin/B.kt', '@Config(qualifiers = "tv", sdk = 35)\nclass B\n')
        tree.write('composeApp/src/androidHostTest/kotlin/C.kt', '@Config(qualifiers = "w411dp")\nclass C\n')
        tree.write('composeApp/src/desktopTest/kotlin/D.kt', '@Config(sdk = [21])\nclass D\n')
        self.assertEqual([26, 35, 36, 37], runtimes.levels(tree.directory))

    def test_this_repository_prefetches_the_levels_its_host_tests_use(self):
        levels = runtimes.levels(ROOT)
        self.assertEqual(sorted(set(levels)), levels)
        self.assertIn(26, levels)
        self.assertIn(37, levels)


class Runner:
    def __init__(self, root, statuses):
        self.root = root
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
        return subprocess.CompletedProcess(command, status)

    def fetches(self):
        return [call for call in self.calls if call[-1] != runtimes.WRITE_CLASSPATH]


class FetchTest(unittest.TestCase):
    def tree(self):
        tree = Tree(self)
        tree.write('composeApp/build.gradle.kts', 'compileSdk = 36\n')
        tree.write('composeApp/src/androidHostTest/kotlin/A.kt', '@Config(sdk = [26])\nclass A\n')
        tree.write('gradlew', '')
        tree.write('scripts/ci/RobolectricRuntimes.java', '')
        return tree

    def fetch(self, statuses):
        tree = self.tree()
        run = Runner(tree.directory, statuses)
        slept = []
        status = runtimes.fetch(root=tree.directory, run=run, sleep=slept.append, log=lambda text: None)
        return status, run, slept, tree

    def test_gradle_supplies_the_classpath_and_every_level_is_fetched(self):
        status, run, slept, tree = self.fetch([0])
        self.assertEqual(0, status)
        self.assertTrue(run.calls[0][-1].endswith(runtimes.WRITE_CLASSPATH))
        fetched, = run.fetches()
        self.assertEqual('/jars/robolectric.jar' + os.pathsep + '/jars/guava.jar', fetched[2])
        self.assertEqual([str(tree.directory / 'scripts/ci/RobolectricRuntimes.java'), '26', '36'], fetched[3:])
        self.assertTrue(fetched[0].endswith('java'))
        self.assertEqual([], slept)

    def test_a_refused_download_is_retried_with_a_growing_backoff(self):
        status, run, slept, _ = self.fetch([1, 1, 0])
        self.assertEqual(0, status)
        self.assertEqual(3, len(run.fetches()))
        self.assertEqual([20, 40], slept)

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

    def test_the_shared_step_restores_fetches_and_saves_the_same_cache(self):
        step = (ACTION_DIR / 'action.yml').read_text()
        self.assertIn(f'path: {CACHE_PATH}', step)
        self.assertIn("key: robolectric-${{ runner.os }}-${{ hashFiles('composeApp/build.gradle.kts') }}", step)
        self.assertIn("restore-keys: robolectric-${{ runner.os }}-", step)
        fetch = step.index('Fetch the Robolectric Android runtimes')
        self.assertIn("if: steps.restore.outputs.cache-hit != 'true'", step[fetch:fetch + 200])
        self.assertIn('python3 scripts/ci/robolectric-runtimes.py fetch', step[fetch:])
        save = step.index('Save the Robolectric Android runtimes')
        self.assertIn(f"if: {BRANCH_CACHE_GUARD} && steps.restore.outputs.cache-hit != 'true'", step[save:])
        self.assertIn('key: ${{ steps.restore.outputs.cache-primary-key }}', step[save:])

    def test_the_shared_step_saves_only_on_edge_or_main(self):
        saving = [step for step in cache.workflow_steps((ACTION_DIR / 'action.yml').read_text())
                  if cache.saves_cache(step)]
        self.assertEqual(1, len(saving))
        self.assertFalse(cache.writes_cache_off_edge_and_main(saving[0]))
        self.assertIn((ACTION_DIR / 'action.yml').name,
                      {name for name, _ in cache.WorkflowCacheSaveTest().saving_steps()})


if __name__ == '__main__':
    unittest.main()