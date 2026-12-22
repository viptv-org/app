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


def job(name):
    workflow = (ROOT / '.github/workflows/app-checks.yml').read_text()
    match = re.search(rf'^  {name}:\n(.*?)(?=^  [\w-]+:\n|\Z)', workflow, re.M | re.S)
    if match is None:
        raise AssertionError(f'app-checks.yml has no {name} job')
    return match.group(1)


class AppGateTest(unittest.TestCase):
    def jobs(self, event):
        jobs = {name: {'result': 'success'} for name in gate.expected(event)}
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

    def test_the_gate_lists_exactly_the_jobs_app_checks_waits_for(self):
        needs = re.search(r'^  checks:\n(?:.*\n)*?    needs: \[([^\]]+)\]', (ROOT / '.github/workflows/app-checks.yml').read_text(), re.M)
        self.assertIsNotNone(needs)
        waited = {name.strip() for name in needs.group(1).split(',')}
        for event in ('push', 'pull_request'):
            self.assertEqual(waited, set(gate.expected(event)))


class AndroidHostTestJobTest(unittest.TestCase):
    def test_the_job_runs_the_host_tests_through_the_retry_wrapper(self):
        step = job('android-host-test')
        gradle = [line for line in step.splitlines() if ':composeApp:testAndroidHostTest' in line]
        self.assertEqual(1, len(gradle), step)
        self.assertIn('scripts/ci/gradle-retry.sh ./gradlew', gradle[0])
        self.assertIn('android-actions/setup-android@v4', step)

    def test_the_job_reports_the_count_and_duration_even_when_tests_fail(self):
        step = job('android-host-test')
        report = re.search(r'- name: Report the host test count and duration\n(.*?)(?=\n      - |\Z)', step, re.S)
        self.assertIsNotNone(report)
        self.assertIn('if: always()', report.group(1))
        self.assertIn('scripts/ci/android-host-tests.py summary', report.group(1))
        self.assertIn('composeApp/build/test-results/testAndroidHostTest', report.group(1))
        self.assertIn('HOST_TEST_SECONDS: ${{ steps.host.outputs.seconds }}', report.group(1))

    def test_pull_requests_only_restore_the_gradle_cache(self):
        self.assertIn("cache-read-only: ${{ github.event_name == 'pull_request' }}", job('android-host-test'))

    def test_the_robolectric_runtimes_are_restored_before_the_tests_and_saved_outside_pull_requests(self):
        step = job('android-host-test')
        restore = step.index('Restore the Robolectric Android runtimes')
        tests = step.index('Run the Android host tests')
        save = step.index('Save the Robolectric Android runtimes')
        self.assertLess(restore, tests)
        self.assertLess(tests, save)
        saving = step[save:tests] if save < tests else step[save:]
        self.assertIn("if: github.event_name != 'pull_request' && steps.robolectric.outputs.cache-hit != 'true'", saving)
        self.assertEqual(2, step.count('path: ~/.m2/repository/org/robolectric'))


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
    def test_shards_restore_the_native_prep_gradle_home(self):
        prep, shard = job('native-prep'), job('desktop-test')
        instance = re.search(r'GRADLE_BUILD_ACTION_CACHE_KEY_JOB_INSTANCE: (\S+)', prep)
        self.assertIsNotNone(instance)
        self.assertIn(f'GRADLE_BUILD_ACTION_CACHE_KEY_JOB_INSTANCE: {instance.group(1)}', shard)
        self.assertIn('GRADLE_BUILD_ACTION_CACHE_KEY_JOB: native-prep', shard)
        self.assertIn(':composeApp:resolveDesktopTestRuntimeClasspath', prep)


if __name__ == '__main__':
    unittest.main()
