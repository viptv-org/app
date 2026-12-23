import importlib.util
from pathlib import Path
import os
import re
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[3]
BRANCH_CACHE_READ_ONLY = "${{ github.ref != 'refs/heads/edge' && github.ref != 'refs/heads/main' }}"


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
    def jobs(self, event, ref='refs/heads/edge'):
        return {name: {'result': result} for name, result in gate.expected(event, ref).items()}

    def test_event_specific_skips_are_allowed(self):
        for event in ('push', 'workflow_dispatch', 'pull_request'):
            self.assertTrue(gate.validate(self.jobs(event), event))
        self.assertTrue(gate.validate(self.jobs('push', 'refs/heads/main'), 'push', 'refs/heads/main'))

    def test_the_decision_job_runs_only_for_a_push_to_main(self):
        self.assertEqual('success', gate.expected('push', 'refs/heads/main')['decide'])
        for event, ref in (('push', 'refs/heads/edge'), ('workflow_dispatch', 'refs/heads/edge'),
                           ('pull_request', 'refs/heads/edge')):
            with self.subTest(event=event, ref=ref):
                self.assertEqual('skipped', gate.expected(event, ref)['decide'])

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
        for event, ref in (('push', 'refs/heads/edge'), ('push', 'refs/heads/main'), ('pull_request', 'refs/heads/edge')):
            self.assertEqual(waited, set(gate.expected(event, ref)))


class MainDecisionJobTest(unittest.TestCase):
    def test_a_push_to_main_decides_before_the_checks(self):
        decide = job('decide')
        self.assertIn("if: github.event_name == 'push' && github.ref == 'refs/heads/main'\n", decide)
        self.assertIn('actions: read\n', decide)
        self.assertIn('run: ${{ steps.main.outputs.run }}\n', decide)
        self.assertIn('python3 scripts/ci/main-checks-needed.py --repo "$GITHUB_REPOSITORY"', decide)
        self.assertIn('--sha "$GITHUB_SHA" --out "$GITHUB_OUTPUT"', decide)

    def test_every_check_job_runs_only_when_the_decision_says_so(self):
        for name in ('compile-android', 'compile-wasm', 'compile-ios', 'compile-android-app', 'linux-mpv-runtime',
                     'android-host-test', 'licences', 'baseline-profile'):
            with self.subTest(name):
                step = job(name)
                self.assertIn('needs: decide\n', step)
                self.assertIn("needs.decide.outputs.run != 'false'", step)
        dependencies = {'native-prep': 'linux-mpv-runtime', 'desktop-test': 'native-prep',
                        'ios-simulator': 'desktop-test'}
        for name, dependency in dependencies.items():
            with self.subTest(name):
                step = job(name)
                self.assertRegex(step, rf'needs: \[decide, {dependency}\]')
                self.assertIn("needs.decide.outputs.run != 'false'", step)
                self.assertIn(f"needs.{dependency}.result == 'success'", step)
        self.assertIn("if: ${{ always() && needs.decide.outputs.run != 'false' }}", job('checks'))

    def test_the_kotlin_native_caches_are_saved_on_edge_as_well_as_main(self):
        guard = "(github.ref == 'refs/heads/edge' || github.ref == 'refs/heads/main')"
        self.assertIn(f"if: {guard} && steps.konan.outputs.cache-hit != 'true'",
                      job('compile-ios'))
        simulator = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertIn(f"if: {guard} && steps.konan.outputs.cache-hit != 'true'", simulator)


class DependencyGuardTest(unittest.TestCase):
    EXEMPT = {'checks', 'flake-issues'}
    STATUS = re.compile(r'\b(?:always|success|failure|cancelled)\(\)|!\s*cancelled\(\)')

    def names(self):
        workflow = (ROOT / '.github/workflows/app-checks.yml').read_text()
        return re.findall(r'^  ([A-Za-z0-9_-]+):\s*$', workflow.split('\njobs:\n', 1)[1], re.M)

    def needs(self, step):
        match = re.search(r'^    needs: (.+)$', step, re.M)
        if match is None:
            return []
        value = match.group(1).strip()
        return [name.strip() for name in value[1:-1].split(',')] if value.startswith('[') else [value]

    def test_a_status_condition_repeats_every_dependency_that_can_fail(self):
        for name in self.names():
            if name in self.EXEMPT:
                continue
            step = job(name)
            condition = re.search(r'^    if: (.+)$', step, re.M)
            if condition is None or self.STATUS.search(condition.group(1)) is None:
                continue
            for dependency in self.needs(step):
                if dependency == 'decide':
                    continue
                with self.subTest(job=name, dependency=dependency):
                    self.assertIn(f"needs.{dependency}.result == 'success'", condition.group(1))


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

    def test_the_job_restores_the_robolectric_runtimes_before_the_tests(self):
        step = job('android-host-test')
        self.assertIn(BRANCH_CACHE_READ_ONLY, step)
        restore = step.index('uses: ./.github/actions/robolectric-runtimes')
        tests = step.index('Run the Android host tests')
        self.assertLess(restore, tests)
        self.assertEqual(1, step.count('uses: ./.github/actions/robolectric-runtimes'))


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
