import importlib.util
from pathlib import Path
import os
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[3]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, ROOT / path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


gate = load('gate', 'scripts/ci/check-app-jobs.py')
regression = load('regression', 'scripts/ci/desktop-regression.py')


class AppGateTest(unittest.TestCase):
    def jobs(self, event):
        jobs = {name: {'result': 'success'} for name in (
            'compile-android', 'submodule-guard', 'compile-wasm', 'compile-ios',
            'compile-android-app', 'ios-simulator', 'linux-mpv-runtime', 'native-prep', 'desktop-test', 'baseline-profile')}
        jobs['compile-android' if event == 'pull_request' else 'submodule-guard']['result'] = 'skipped'
        return jobs

    def test_event_specific_skips_are_allowed(self):
        for event in ('push', 'workflow_dispatch', 'pull_request'):
            self.assertTrue(gate.validate(self.jobs(event), event))

    def test_missing_failed_cancelled_or_skipped_required_job_fails(self):
        for event in ('push', 'pull_request'):
            for name, job in self.jobs(event).items():
                for result in ('failure', 'cancelled', 'skipped'):
                    if job['result'] == result:
                        continue
                    jobs = self.jobs(event)
                    jobs[name]['result'] = result
                    with self.subTest(event=event, name=name, result=result):
                        self.assertFalse(gate.validate(jobs, event))
                jobs = self.jobs(event)
                del jobs[name]
                self.assertFalse(gate.validate(jobs, event))


class ShardCoverageTest(unittest.TestCase):
    def workflow_shards(self):
        workflow = (ROOT / '.github/workflows/app-checks.yml').read_text()
        match = re.search(r'^\s*shard:\s*\[([^\]]+)\]', workflow, re.M)
        self.assertIsNotNone(match)
        shards = [int(item.strip()) for item in match.group(1).split(',')]
        self.assertEqual(list(range(len(shards))), shards)
        return len(shards)

    def shard(self, index, mode='list', total=None):
        total = self.workflow_shards() if total is None else total
        return subprocess.run([str(ROOT / 'tools/desktop-test-shards.sh'), mode],
                              env=dict(os.environ, SHARDS=str(total), SHARD=str(index)),
                              text=True, capture_output=True)

    def test_all_desktop_classes_are_assigned_once(self):
        total = self.workflow_shards()
        every = {str(path.relative_to(source).with_suffix('')).replace('/', '.'): path
                 for source in (ROOT / "composeApp/src" / name / "kotlin" for name in ("desktopTest", "commonTest"))
                 for path in source.rglob("*Test.kt")}
        real_player = {name for name, path in every.items() if re.search(r'^@RealPlayerTest\s*$', path.read_text(), re.M)}
        expected = set(every) - real_player
        self.assertIn("org.viptv.app.player.SubtitleSyncTest", expected)
        self.assertIn("org.viptv.app.MpvNativeTest", real_player)
        self.assertEqual(sorted(real_player), self.shard(0, 'real-player', total=total).stdout.splitlines())
        assigned = []
        for index in range(total):
            result = self.shard(index, total=total)
            self.assertEqual(0, result.returncode, result.stderr)
            classes = result.stdout.splitlines()
            self.assertTrue(classes)
            assigned.extend(classes)
        self.assertEqual(expected, set(assigned))
        self.assertEqual(len(expected), len(assigned))
        self.assertEqual(0, self.shard(0, 'check', total=total).returncode)

    def test_invalid_shard_configuration_fails(self):
        total = self.workflow_shards()
        for index, shards in ((0, 0), (total, total), (-1, total), ('oops', total)):
            self.assertNotEqual(0, self.shard(index, total=shards).returncode)


class ShardGradleCacheTest(unittest.TestCase):
    def job(self, name):
        workflow = (ROOT / '.github/workflows/app-checks.yml').read_text()
        match = re.search(rf'^  {name}:\n(.*?)(?=^  [\w-]+:\n|\Z)', workflow, re.M | re.S)
        self.assertIsNotNone(match)
        return match.group(1)

    def test_shards_restore_the_native_prep_gradle_home(self):
        prep, shard = self.job('native-prep'), self.job('desktop-test')
        instance = re.search(r'GRADLE_BUILD_ACTION_CACHE_KEY_JOB_INSTANCE: (\S+)', prep)
        self.assertIsNotNone(instance)
        self.assertIn(f'GRADLE_BUILD_ACTION_CACHE_KEY_JOB_INSTANCE: {instance.group(1)}', shard)
        self.assertIn('GRADLE_BUILD_ACTION_CACHE_KEY_JOB: native-prep', shard)
        self.assertIn(':composeApp:resolveDesktopTestRuntimeClasspath', prep)


if __name__ == '__main__':
    unittest.main()
