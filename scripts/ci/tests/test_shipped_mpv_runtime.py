import importlib.util
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('shipped_mpv_runtime', ROOT / 'scripts/ci/shipped-mpv-runtime.py')
shipped = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shipped)


def artifact(run, created='2026-01-01T00:00:00Z', branch='edge', expired=False, fork=False):
    return {'expired': expired, 'created_at': created,
            'workflow_run': {'id': run, 'head_branch': branch, 'repository_id': 1, 'head_repository_id': 2 if fork else 1}}


class Clock:
    def __init__(self):
        self.now = 0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


class NewestRunTest(unittest.TestCase):
    def test_the_newest_artifact_of_an_allowed_branch_wins(self):
        found = [artifact(1, '2026-01-01T00:00:00Z'), artifact(2, '2026-01-03T00:00:00Z'), artifact(3, '2026-01-02T00:00:00Z', 'main')]
        self.assertEqual(2, shipped.newest_run(found, {'edge', 'main'}))

    def test_another_branch_a_fork_and_an_expired_artifact_never_count(self):
        for unusable in (artifact(1, branch='fix/other'), artifact(1, fork=True), artifact(1, expired=True)):
            with self.subTest(unusable):
                self.assertIsNone(shipped.newest_run([unusable], {'edge', 'main'}))


class WaitForRunTest(unittest.TestCase):
    def wait(self, answers):
        clock, answers = Clock(), iter(answers)

        def find():
            answer = next(answers, [])
            if isinstance(answer, Exception):
                raise answer
            return answer
        return shipped.wait_for_run(find, {'edge'}, clock=clock, sleep=clock.sleep), clock.now

    def test_an_artifact_that_exists_is_taken_at_once(self):
        self.assertEqual((7, 0), self.wait([[artifact(7)]]))

    def test_it_waits_while_app_checks_builds_the_runtime_and_past_a_failed_request(self):
        self.assertEqual((7, 3 * shipped.POLL), self.wait([[], OSError('502'), [], [artifact(7)]]))

    def test_a_runtime_that_never_turns_up_fails_the_job(self):
        with self.assertRaisesRegex(SystemExit, 'The mpv runtime the app ships is missing'):
            self.wait([])


class RealPlayerJobTest(unittest.TestCase):
    def setUp(self):
        self.job = (ROOT / '.github/workflows/app-real-player.yml').read_text()
        self.checks = (ROOT / '.github/workflows/app-checks.yml').read_text()

    def test_the_job_has_no_other_mpv_to_fall_back_on(self):
        self.assertEqual(['libdbus-1-dev'], re.search(r'APT_PACKAGES: (.+)', self.job).group(1).split())
        self.assertNotIn('build_linux_mpv_runtime', self.job)
        self.assertNotIn('continue-on-error', self.job.split('- name: Test real-player classes')[0])

    def test_the_tests_run_on_the_downloaded_runtime(self):
        steps = ['scripts/ci/shipped-mpv-runtime.py', 'run-id: ${{ steps.mpv.outputs.run }}',
                 'echo "VIPTV_MPV_RUNTIME_DIR=$RUNNER_TEMP/linux-mpv/runtime" >> "$GITHUB_ENV"', '- name: Test real-player classes']
        self.assertEqual(sorted(self.job.index(step) for step in steps), [self.job.index(step) for step in steps])

    def test_app_checks_names_the_artifact_after_the_recipe(self):
        self.assertIn('artifact: ${{ steps.key.outputs.key }}\n', self.checks)
        self.assertIn('name: ${{ steps.key.outputs.key }}\n', self.checks)
        self.assertIn('name: ${{ needs.linux-mpv-runtime.outputs.artifact }}\n', self.checks)


if __name__ == '__main__':
    unittest.main()
