import importlib.util
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('macos_run', ROOT / 'scripts/ci/macos-run.py')
macos = importlib.util.module_from_spec(spec)
spec.loader.exec_module(macos)

CAPACITY = 'Due to capacity constraints, jobs targeting macOS arm64 runners may experience longer queue times.'
LOST = ['The job was not acquired by Runner of type hosted even after multiple attempts', CAPACITY]
EVICTED = ['Canceling since a higher priority waiting request for ios-simulator-refs/heads/edge exists', CAPACITY]
HUMAN = ['The run was canceled by @someone.', CAPACITY]


def attempt(conclusion, notes=(), steps=0, jobs=True):
    return {'conclusion': conclusion, 'notes': list(notes), 'steps': [{}] * steps, 'jobs': jobs}


def sibling(run_id, status='queued', sha='old', repository=1):
    return {'id': run_id, 'status': status, 'head_sha': sha, 'head_repository': {'id': repository}, 'html_url': f'https://example.test/{run_id}'}


class FakeGitHub:
    def __init__(self, *attempts, event='pull_request', newer=False, errors=0, refuse=False, lose_reply=False):
        self.attempts, self.event, self.newer, self.errors = attempts, event, newer, errors
        self.refuse, self.lose_reply = refuse, lose_reply
        self.current, self.stale, self.requeued = 0, 0, []

    def run(self, run_id):
        if self.errors:
            self.errors -= 1
            raise OSError('HTTP 502')
        index = self.current
        if self.stale:
            self.stale -= 1
            index -= 1
        conclusion = self.attempts[index]['conclusion']
        return {'id': run_id, 'run_attempt': index + 1, 'event': self.event, 'head_branch': 'topic',
                'head_sha': 'new', 'head_repository': {'id': 1},
                'path': '.github/workflows/ios-simulator.yml', 'html_url': 'https://example.test/run',
                'status': 'completed' if conclusion else 'in_progress',
                'conclusion': 'failure' if conclusion == 'cancelled' and self.attempts[index]['jobs'] else conclusion}

    def jobs(self, run_id):
        now = self.attempts[self.current]
        return [{'id': 70 + self.current, 'conclusion': now['conclusion'], 'steps': now['steps']}] if now['jobs'] else []

    def messages(self, job_id):
        return self.attempts[job_id - 70]['notes']

    def runs(self, workflow, event, branch, sha=''):
        return [sibling(9)] if self.newer else [sibling(5, sha='new')]

    def requeue(self, run_id, job_id):
        self.requeued.append(job_id)
        if self.refuse:
            raise OSError('HTTP 403')
        self.current += 1
        self.stale = 1
        if self.lose_reply:
            self.stale = 0
            raise OSError('timeout')


def follow(github, limit=10_000):
    now = [0]

    def sleep(seconds):
        now[0] += seconds
    return macos.follow(github, 5, limit, sleep=sleep, clock=lambda: now[0])


class FollowTest(unittest.TestCase):
    def test_a_job_that_never_got_a_runner_is_requeued_until_it_runs(self):
        github = FakeGitHub(attempt('cancelled', LOST), attempt('cancelled', LOST), attempt('success', steps=9))
        self.assertIsNone(follow(github))
        self.assertEqual([70, 71], github.requeued)

    def test_a_failure_after_a_requeue_still_blocks(self):
        github = FakeGitHub(attempt('cancelled', LOST), attempt('failure', steps=9))
        self.assertIn('finished as failure', follow(github))
        self.assertEqual([70], github.requeued)

    def test_real_failures_timeouts_and_human_cancels_are_never_requeued(self):
        for result in (attempt('failure', steps=9), attempt('timed_out', steps=9), attempt('cancelled', HUMAN),
                       attempt('cancelled', HUMAN, steps=9), attempt('cancelled', [CAPACITY]), attempt('cancelled', LOST, steps=3)):
            for event in ('push', 'pull_request'):
                with self.subTest(result=result, event=event):
                    github = FakeGitHub(result, event=event)
                    self.assertIsNotNone(follow(github))
                    self.assertEqual([], github.requeued)

    def test_an_evicted_run_is_requeued_while_it_is_still_wanted(self):
        for result, target in ((attempt('cancelled', EVICTED), 70), (attempt('cancelled', EVICTED, steps=4), 70),
                               (attempt('cancelled', jobs=False), 0)):
            github = FakeGitHub(result, attempt('success', steps=9), event='push')
            self.assertIsNone(follow(github))
            self.assertEqual([target], github.requeued)

    def test_a_replaced_pull_request_run_is_left_alone(self):
        github = FakeGitHub(attempt('cancelled', LOST), newer=True)
        self.assertIn('newer run', follow(github))
        self.assertEqual([], github.requeued)

    def test_requeues_are_bounded_and_the_message_names_the_shortage(self):
        github = FakeGitHub(*[attempt('cancelled', LOST)] * 20)
        self.assertIn('no free runner', follow(github))
        self.assertEqual(macos.MAX_REQUEUES, len(github.requeued))

    def test_a_requeue_with_a_lost_reply_is_not_repeated_and_a_refused_one_is_bounded(self):
        github = FakeGitHub(attempt('cancelled', LOST), attempt('success', steps=9), lose_reply=True)
        self.assertIsNone(follow(github))
        self.assertEqual([70], github.requeued)
        github = FakeGitHub(attempt('cancelled', LOST), refuse=True)
        self.assertIsNotNone(follow(github))
        self.assertEqual(macos.MAX_REQUEUES, len(github.requeued))

    def test_api_errors_are_retried_and_waiting_ends_at_the_deadline(self):
        self.assertIsNone(follow(FakeGitHub(attempt('success', steps=9), errors=3)))
        self.assertIn('ran out of time', follow(FakeGitHub(attempt(None)), limit=300))


class EndReplacedTest(unittest.TestCase):
    def ended(self, *runs, event='pull_request', error=None):
        github, ended = FakeGitHub(attempt(None), event=event), []

        def cancel(run_id):
            if error:
                raise error
            ended.append(run_id)
        github.runs, github.force_cancel = lambda *_: list(runs), cancel
        macos.end_replaced(github, 5)
        return ended

    def test_only_older_unfinished_runs_of_other_commits_in_the_same_branch_end(self):
        self.assertEqual([4, 3], self.ended(
            sibling(6), sibling(5, sha='new'), sibling(4), sibling(3, 'in_progress'), sibling(2, 'completed'),
            sibling(1, sha='new'), sibling(0, repository=2)))

    def test_pushes_are_left_alone_and_a_refusal_does_not_fail_the_run(self):
        self.assertEqual([], self.ended(sibling(4), event='push'))
        self.assertEqual([], self.ended(sibling(4), error=OSError('HTTP 403')))


class WorkflowTest(unittest.TestCase):
    def text(self, name):
        return (ROOT / '.github/workflows' / name).read_text()

    def triggers(self, name):
        return re.search(r'^on:\n(.*?)^permissions:', self.text(name), re.M | re.S).group(1)

    def test_the_simulator_runs_whenever_app_checks_waits_for_it(self):
        simulator, checks = self.triggers('ios-simulator.yml'), self.triggers('app-checks.yml')
        for trigger in ('  pull_request:\n    branches: [edge, main]\n', '  push:\n    branches: [edge, main]\n', '  workflow_dispatch:\n'):
            self.assertIn(trigger, simulator)
            self.assertIn(trigger, checks)
        self.assertNotIn('paths', simulator)
        self.assertNotIn('continue-on-error', self.text('ios-simulator.yml'))
        self.assertIn('--workflow ios-simulator.yml', self.text('app-checks.yml'))

    def test_a_stuck_macos_job_cannot_hold_a_pull_request_group(self):
        self.assertIsNone(re.search(r'runs-on:.*macos', self.text('app-checks.yml')))
        group = re.search(r'^concurrency:\n  group: (.+)\n(.*)', self.text('ios-simulator.yml'), re.M)
        self.assertIn("(github.event_name == 'pull_request' || github.run_attempt > 1) && github.run_id", group.group(1))
        self.assertNotIn('cancel-in-progress', self.text('ios-simulator.yml'))

    def test_every_macos_workflow_is_followed(self):
        named = {path.name for path in (ROOT / '.github/workflows').glob('*.yml') if re.search(r'^\s*(runs-on|os):.*macos', path.read_text(), re.M)}
        self.assertEqual({'ios-simulator.yml', 'platform-builds.yml'}, named)
        name = re.match(r'name: (.+)', self.text('platform-builds.yml')).group(1)
        self.assertIn(f'workflows: [{name}]', self.text('macos-requeue.yml'))


if __name__ == '__main__':
    unittest.main()
