import importlib.util
from pathlib import Path
import re
import tempfile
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


def simulator_job(run_id, conclusion='success'):
    return {'id': run_id * 10, 'name': macos.SIMULATOR_JOB, 'status': 'completed', 'conclusion': conclusion}


def gate_run(run_id, sha='abc', conclusion='success', job='success'):
    return {'id': run_id, 'head_sha': sha, 'conclusion': conclusion, 'job': job}


def edge_run(run_id, status='queued', conclusion=None, jobs=None, branch='edge', sha='edge'):
    return {
        'id': run_id, 'status': status, 'conclusion': conclusion, 'event': 'push', 'head_branch': branch,
        'head_sha': sha, 'run_attempt': 1, 'path': '.github/workflows/ios-simulator.yml',
        'html_url': f'https://example.test/{run_id}',
        'jobs': jobs if jobs is not None else [{'id': run_id * 100, 'status': status, 'conclusion': conclusion, 'steps': []}],
    }


class FakeGitHub:
    def __init__(self, *attempts, event='pull_request', newer=False, errors=0, refuse=False, lose_reply=False,
                 edge=(), clock=lambda: 0, branch='topic', checks=()):
        self.attempts, self.event, self.newer, self.errors = attempts, event, newer, errors
        self.refuse, self.lose_reply = refuse, lose_reply
        self.edge, self.clock = list(edge), clock
        self.branch, self.checks, self.calls = branch, list(checks), 0
        self.current, self.stale, self.requeued, self.requeue_times = 0, 0, [], []

    def run(self, run_id):
        self.calls += 1
        for edge in self.edge:
            if edge['id'] == run_id:
                return {key: value for key, value in edge.items() if key != 'jobs'}
        if self.errors:
            self.errors -= 1
            raise OSError('HTTP 502')
        index = self.current
        if self.stale:
            self.stale -= 1
            index -= 1
        conclusion = self.attempts[index]['conclusion']
        return {'id': run_id, 'run_attempt': index + 1, 'event': self.event, 'head_branch': self.branch,
                'head_sha': 'new', 'head_repository': {'id': 1},
                'path': '.github/workflows/ios-simulator.yml', 'html_url': 'https://example.test/run',
                'status': 'completed' if conclusion else 'in_progress',
                'conclusion': 'failure' if conclusion == 'cancelled' and self.attempts[index]['jobs'] else conclusion}

    def jobs(self, run_id):
        self.calls += 1
        for edge in self.edge:
            if edge['id'] == run_id:
                return edge['jobs']
        now = self.attempts[self.current]
        return [{'id': 70 + self.current, 'conclusion': now['conclusion'], 'steps': now['steps']}] if now['jobs'] else []

    def messages(self, job_id):
        self.calls += 1
        for edge in self.edge:
            for job in edge['jobs']:
                if job['id'] == job_id:
                    return job.get('notes', [])
        return self.attempts[job_id - 70]['notes']

    def runs(self, workflow, event, branch, sha=''):
        self.calls += 1
        if workflow == macos.APP_CHECKS:
            return self.checks
        if event == 'push' and branch == 'edge':
            return [edge for edge in self.edge if edge['head_branch'] == 'edge']
        return [sibling(9)] if self.newer else [sibling(5, sha='new')]

    def requeue(self, run_id, job_id):
        self.calls += 1
        self.requeued.append(job_id)
        self.requeue_times.append(self.clock())
        if self.refuse:
            raise OSError('HTTP 403')
        self.current += 1
        self.stale = 1
        if self.lose_reply:
            self.stale = 0
            raise OSError('timeout')


def follow(github, limit=10_000, tick=None):
    now = [0]

    def sleep(seconds):
        now[0] += seconds
        if tick:
            tick(github, now[0])
    github.clock = lambda: now[0]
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

    def test_a_run_without_a_runner_is_requeued_for_as_long_as_the_job_may_wait(self):
        budget = macos.FOLLOW_MINUTES * 60
        lost = [attempt('cancelled', LOST)] * 200
        github = FakeGitHub(*lost, attempt('success', steps=9))
        self.assertIsNone(follow(github, limit=budget))
        self.assertEqual(200, len(github.requeued))
        github = FakeGitHub(*lost * 2)
        problem = follow(github, limit=budget)
        for part in ('https://example.test/run', 'ran out of time', f're-queues for want of a runner: {len(github.requeued)}', 'Nothing in this change failed'):
            self.assertIn(part, problem)
        self.assertGreater(github.requeue_times[-1], budget - 5 * 60)

    def test_a_requeue_with_a_lost_reply_is_not_repeated_and_a_refused_one_is_tried_again(self):
        github = FakeGitHub(attempt('cancelled', LOST), attempt('success', steps=9), lose_reply=True)
        self.assertIsNone(follow(github))
        self.assertEqual([70], github.requeued)
        github = FakeGitHub(attempt('cancelled', LOST), attempt('success', steps=9), refuse=True)

        def accepts_again(github, now):
            github.refuse = now < 3600
        self.assertIsNone(follow(github, tick=accepts_again))
        self.assertGreaterEqual(github.requeue_times[-1], 3600)

    def test_api_errors_are_retried_and_waiting_ends_at_the_deadline(self):
        self.assertIsNone(follow(FakeGitHub(attempt('success', steps=9), errors=3)))
        self.assertIn('ran out of time', follow(FakeGitHub(attempt(None)), limit=300))


class HoldbackTest(unittest.TestCase):
    def requeue_time(self, edge, event='pull_request', tick=None, limit=10_000, checks=()):
        edges = edge if isinstance(edge, list) else [edge]
        github = FakeGitHub(attempt('cancelled', LOST), attempt('success', steps=9), event=event, edge=edges, checks=checks)
        self.assertIsNone(follow(github, limit=limit, tick=tick))
        self.assertEqual([70], github.requeued)
        return github.requeue_times[0]

    def test_a_pull_request_waits_while_an_edge_run_has_no_runner(self):
        edge = edge_run(900)

        def edge_gets_a_runner(github, now):
            if now >= 60:
                edge.update(status='in_progress', jobs=[{'id': 901, 'status': 'in_progress', 'conclusion': None, 'steps': [{}]}])
        requeued = self.requeue_time(edge, tick=edge_gets_a_runner)
        self.assertGreaterEqual(requeued, 60)
        self.assertLess(requeued, macos.PULL_REQUEST_HOLDBACK)

    def test_a_pull_request_is_held_back_for_no_longer_than_the_stated_limit(self):
        requeued = self.requeue_time(edge_run(900))
        self.assertEqual(macos.PULL_REQUEST_HOLDBACK, requeued)

    def test_an_edge_run_that_is_running_succeeded_or_failed_does_not_hold_a_pull_request(self):
        cases = {
            'running': edge_run(900, status='in_progress', jobs=[{'id': 901, 'status': 'in_progress', 'conclusion': None, 'steps': [{}]}]),
            'succeeded': edge_run(900, status='completed', conclusion='success', jobs=[]),
            'failed': edge_run(900, status='completed', conclusion='failure',
                               jobs=[{'id': 901, 'status': 'completed', 'conclusion': 'failure', 'steps': [{}]}]),
        }
        for name, edge in cases.items():
            with self.subTest(name):
                self.assertEqual(0, self.requeue_time(edge, checks=[check(40, 'edge')]))

    def without_a_runner(self):
        lost = [{'id': 901, 'status': 'completed', 'conclusion': 'cancelled', 'steps': [], 'notes': LOST}]
        return {'lost': edge_run(900, status='completed', conclusion='failure', jobs=lost),
                'cancelled while pending': edge_run(900, status='completed', conclusion='cancelled', jobs=[])}

    def test_an_edge_run_that_ended_without_a_runner_holds_a_pull_request_until_it_is_requeued(self):
        for name, edge in self.without_a_runner().items():
            with self.subTest(name):
                def edge_gets_a_runner(github, now):
                    if now >= 60:
                        edge.update(status='in_progress', conclusion=None, jobs=[{'id': 902, 'status': 'in_progress', 'conclusion': None, 'steps': [{}]}])
                checks = [check(50, 'newer'), check(40, 'edge')]
                self.assertEqual(macos.HOLD_POLL, self.requeue_time(edge, tick=edge_gets_a_runner, checks=checks))

    def test_an_edge_run_that_nobody_requeues_now_does_not_hold_a_pull_request(self):
        cases = {'no checks': [], 'its checks ended': [check(50, 'newer'), check(40, 'edge', 'completed')],
                 'an older commit goes first': [check(40, 'edge'), check(30, 'older')]}
        for name, checks in cases.items():
            for state, edge in self.without_a_runner().items():
                with self.subTest(checks=name, edge=state):
                    self.assertEqual(0, self.requeue_time(edge, checks=checks))

    def test_an_edge_run_is_never_held_back_by_a_queued_edge_run(self):
        self.assertEqual(0, self.requeue_time(edge_run(900), event='push'))

    def test_a_pending_edge_run_behind_a_running_one_does_not_hold_a_pull_request(self):
        running = edge_run(899, status='in_progress', jobs=[{'id': 89901, 'status': 'in_progress', 'conclusion': None, 'steps': [{}]}])
        pending = edge_run(900, status='pending', jobs=[])
        self.assertEqual(0, self.requeue_time([running, pending]))


def check(run_id, sha, status='in_progress'):
    return {'id': run_id, 'head_sha': sha, 'head_branch': 'edge', 'status': status}


class EdgeTurnTest(unittest.TestCase):
    def edge(self, *checks, results=None, **kwargs):
        results = results or (attempt('cancelled', LOST), attempt('success', steps=9))
        return FakeGitHub(*results, event='push', branch='edge', checks=checks, **kwargs)

    def test_a_newer_edge_commit_requeues_only_after_the_older_checks_finish(self):
        older = check(40, 'older')

        def older_finishes(github, now):
            if now >= 3600:
                older['status'] = 'completed'
        for lost in (attempt('cancelled', LOST), attempt('cancelled', EVICTED), attempt('cancelled', jobs=False)):
            with self.subTest(lost=lost):
                older['status'] = 'in_progress'
                github = self.edge(check(50, 'new'), older, results=(lost, attempt('success', steps=9)))
                self.assertIsNone(follow(github, tick=older_finishes))
                self.assertEqual(1, len(github.requeued))
                self.assertGreaterEqual(github.requeue_times[0], 3600)

    def test_the_oldest_unfinished_edge_commit_requeues_at_once_whatever_is_pushed_after_it(self):
        github = self.edge(check(70, 'newest', 'queued'), check(60, 'newer'), check(50, 'new'), check(40, 'older', 'completed'))
        self.assertIsNone(follow(github))
        self.assertEqual([0], github.requeue_times)

    def test_only_one_of_several_edge_commits_requeues_at_a_time(self):
        checks = [check(run_id, sha) for run_id, sha in ((60, 'c'), (50, 'b'), (40, 'a'))]
        github = self.edge(*checks)
        turns = {sha: not macos.older_edge_checks_unfinished(github, {'event': 'push', 'head_branch': 'edge', 'head_sha': sha})
                 for sha in 'abc'}
        self.assertEqual({'a': True, 'b': False, 'c': False}, turns)

    def test_a_held_edge_commit_still_reports_a_result_and_the_deadline(self):
        older = check(40, 'older')
        for result, problem in ((attempt('success', steps=9), None), (attempt('failure', steps=9), 'finished as failure'),
                                (attempt('cancelled', LOST), 'ran out of time')):
            with self.subTest(problem=problem):
                github = self.edge(check(50, 'new'), older, results=(result,))
                found = follow(github)
                self.assertIsNone(found) if problem is None else self.assertIn(problem, found)
                self.assertEqual([], github.requeued)

    def test_pushes_to_other_branches_and_pull_requests_do_not_wait_for_edge_checks(self):
        for event, branch in (('push', 'main'), ('pull_request', 'edge')):
            with self.subTest(event=event, branch=branch):
                github = self.edge(check(50, 'new'), check(40, 'older'))
                github.event, github.branch = event, branch
                self.assertIsNone(follow(github))
                self.assertEqual([0], github.requeue_times)


class RequestBudgetTest(unittest.TestCase):
    def requests_per_hour(self, github):
        follow(github, limit=1800)
        return github.calls * 2

    def test_waiting_stays_well_below_the_hourly_limit_of_the_repository_token(self):
        cases = {
            'running': FakeGitHub(attempt(None)),
            'held pull request': FakeGitHub(attempt('cancelled', LOST), attempt(None), edge=[edge_run(900), edge_run(901)]),
            'refused re-queue': FakeGitHub(attempt('cancelled', LOST), refuse=True),
            'held edge commit': FakeGitHub(attempt('cancelled', LOST), event='push', branch='edge',
                                           checks=[check(50, 'new'), check(40, 'older')]),
        }
        for name, github in cases.items():
            with self.subTest(name):
                self.assertLessEqual(self.requests_per_hour(github), 250)


class MainGateTest(unittest.TestCase):
    def root(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        Path(directory.name, 'composeApp').mkdir()
        Path(directory.name, 'build.gradle.kts').write_text('root')
        Path(directory.name, 'composeApp/build.gradle.kts').write_text('app')
        return directory.name

    def test_the_cache_hash_covers_both_gradle_files(self):
        root = self.root()
        first = macos.konan_cache_hash(root)
        self.assertRegex(first, r'^[0-9a-f]{64}$')
        Path(root, 'composeApp/build.gradle.kts').write_text('changed')
        self.assertNotEqual(first, macos.konan_cache_hash(root))

    def fake(self, runs=(), caches=()):
        return GateFake(runs, caches)

    def test_main_starts_only_when_the_commit_has_no_successful_run_or_the_cache_is_missing(self):
        root = self.root()
        digest = macos.konan_cache_hash(root)
        success = gate_run(1)
        failed = gate_run(1, conclusion='failure', job='failure')
        other = gate_run(2, sha='other')
        cache = {'key': f'konan-ios-macOS-ARM64-{digest}'}
        other_cache = {'key': f'konan-ios-macOS-ARM64-{"0" * 64}'}
        linux_cache = {'key': f'konan-ios-Linux-X64-{digest}'}
        cases = [
            ([success], [cache], False),
            ([success], [other_cache], True),
            ([success], [linux_cache], True),
            ([success], [], True),
            ([failed], [cache], True),
            ([other], [cache], True),
            ([], [cache], True),
            ([], [], True),
        ]
        for runs, caches, needed in cases:
            with self.subTest(runs=runs, caches=caches):
                self.assertEqual(needed, macos.main_run_needed(self.fake(runs, caches), 'ios-simulator.yml', 'abc', root))

    def test_a_commit_with_a_successful_simulator_run_is_accepted(self):
        fake = self.fake([gate_run(1), gate_run(2, sha='other')])
        self.assertTrue(macos.successful_run(fake, 'ios-simulator.yml', 'abc'))
        self.assertFalse(macos.successful_run(fake, 'ios-simulator.yml', 'missing'))
        self.assertFalse(macos.successful_run(self.fake([gate_run(1, conclusion='failure', job='failure')]), 'ios-simulator.yml', 'abc'))

    def test_a_run_whose_simulator_job_was_skipped_is_not_a_successful_result(self):
        skipped = gate_run(1, sha='abc', conclusion='success', job='skipped')
        self.assertFalse(macos.successful_run(self.fake([skipped]), 'ios-simulator.yml', 'abc'))
        self.assertFalse(macos.successful_run(self.fake([gate_run(1, sha='abc', job=None)]), 'ios-simulator.yml', 'abc'))


class GateFake:
    def __init__(self, runs=(), caches=()):
        self.runs, self.cache_list = list(runs), list(caches)

    def commit_runs(self, workflow, sha):
        return [run for run in self.runs if run['head_sha'] == sha]

    def caches(self, prefix):
        return [cache for cache in self.cache_list if cache['key'].startswith(prefix)]

    def jobs(self, run_id):
        for run in self.runs:
            if run['id'] == run_id:
                return [simulator_job(run_id, run['job'])] if run.get('job') else []
        return []


class MainFollowFake(FakeGitHub):
    def __init__(self, *attempts, earlier=(), **kwargs):
        super().__init__(*attempts, event='push', **kwargs)
        self.earlier = list(earlier)

    def commit_runs(self, workflow, sha):
        return [run for run in self.earlier if run['head_sha'] == sha]

    def runs(self, workflow, event, branch, sha=''):
        if event == 'push' and branch == 'edge':
            return [edge for edge in self.edge if edge['head_branch'] == 'edge']
        if sha:
            return [sibling(5, sha='new')]
        return super().runs(workflow, event, branch, sha)

    def jobs(self, run_id):
        for run in self.earlier:
            if run['id'] == run_id:
                return [simulator_job(run_id, run['job'])]
        return super().jobs(run_id)


class MainFollowTest(unittest.TestCase):
    def result(self, github, accept=True, limit=10_000):
        now = [0]

        def sleep(seconds):
            now[0] += seconds
        github.clock = lambda: now[0]
        run_id = macos.accept_or_find(github, 'ios-simulator.yml', 'push', 'main', 'new', sleep, accept)
        if run_id is None:
            return None
        return macos.follow(github, run_id, limit, sleep=sleep, clock=lambda: now[0])

    def test_a_successful_run_for_the_commit_is_accepted_straight_away(self):
        github = MainFollowFake(attempt('success', steps=9), earlier=[gate_run(50, 'new')])
        self.assertIsNone(self.result(github))
        self.assertEqual([], github.requeued)

    def test_without_a_result_yet_main_follows_and_requeues_its_own_run(self):
        github = MainFollowFake(attempt('cancelled', LOST), attempt('success', steps=9))
        self.assertIsNone(self.result(github))
        self.assertEqual([70], github.requeued)

    def test_without_a_result_yet_main_fails_when_its_own_run_fails(self):
        github = MainFollowFake(attempt('failure', steps=9))
        self.assertIn('finished as failure', self.result(github))
        self.assertEqual([], github.requeued)

    def test_an_earlier_failed_run_does_not_stop_main_from_passing_on_its_own_run(self):
        github = MainFollowFake(attempt('success', steps=9), earlier=[gate_run(50, 'new', conclusion='failure', job='failure')])
        self.assertIsNone(self.result(github))
        self.assertEqual([], github.requeued)

    def test_a_main_run_whose_simulator_job_was_skipped_is_not_a_successful_result(self):
        github = MainFollowFake(attempt('success', steps=9), earlier=[gate_run(50, 'new', job='skipped')])
        self.assertFalse(macos.successful_run(github, 'ios-simulator.yml', 'new'))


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

    def test_a_push_to_main_decides_the_simulator_job_through_the_gate(self):
        simulator, checks = self.text('ios-simulator.yml'), self.text('app-checks.yml')
        self.assertIn("if: github.event_name == 'push' && github.ref == 'refs/heads/main'", simulator)
        self.assertIn('--main-run-needed', simulator)
        self.assertIn('needs: plan', simulator)
        self.assertIn("needs.plan.outputs.run != 'false'", simulator)
        self.assertIn("key: konan-ios-${{ runner.os }}-${{ runner.arch }}-${{ steps.konan-key.outputs.hash }}", simulator)
        self.assertIn('--konan-cache-hash', simulator)
        self.assertIn('--accept-result', checks)
        self.assertIn('[ "$EVENT" = push ] && [ "$GITHUB_REF" = refs/heads/main ]', checks)
        self.assertIn('--event "$EVENT" --branch "$BRANCH" --sha "$HEAD_SHA"', checks)
        self.assertIn(f'name: {macos.SIMULATOR_JOB}', simulator)

    def test_a_stuck_macos_job_cannot_hold_a_pull_request_group(self):
        self.assertIsNone(re.search(r'runs-on:.*macos', self.text('app-checks.yml')))
        group = re.search(r'^concurrency:\n  group: (.+)\n(.*)', self.text('ios-simulator.yml'), re.M)
        self.assertIn("(github.event_name == 'pull_request' || github.run_attempt > 1) && github.run_id", group.group(1))
        self.assertNotIn('cancel-in-progress', self.text('ios-simulator.yml'))

    def test_each_edge_push_has_its_own_checks_but_shares_the_simulator_queue(self):
        checks = re.search(r'^concurrency:\n  group: (.+)\n  cancel-in-progress: (.+)\n', self.text('app-checks.yml'), re.M)
        self.assertEqual(
            "app-checks-${{ github.event.pull_request.number || (github.event_name == 'push' && "
            "github.ref == 'refs/heads/edge' && github.sha) || github.ref }}", checks.group(1))
        self.assertEqual("${{ github.event_name == 'pull_request' }}", checks.group(2))
        simulator = re.search(r'^concurrency:\n  group: (.+)\n', self.text('ios-simulator.yml'), re.M).group(1)
        self.assertNotIn('github.sha', simulator)

    def test_a_waiting_job_outlasts_the_time_the_script_follows_a_run(self):
        for name in ('app-checks.yml', 'macos-requeue.yml'):
            with self.subTest(name):
                job = self.text(name).split('macos-run.py')[0]
                self.assertGreaterEqual(int(re.findall(r'timeout-minutes: (\d+)', job)[-1]), macos.FOLLOW_MINUTES + 15)
                self.assertNotIn('--minutes', self.text(name))

    def test_every_macos_workflow_is_followed(self):
        named = {path.name for path in (ROOT / '.github/workflows').glob('*.yml') if re.search(r'^\s*(runs-on|os):.*macos', path.read_text(), re.M)}
        self.assertEqual({'ios-simulator.yml', 'platform-builds.yml'}, named)
        name = re.match(r'name: (.+)', self.text('platform-builds.yml')).group(1)
        self.assertIn(f'workflows: [{name}]', self.text('macos-requeue.yml'))


if __name__ == '__main__':
    unittest.main()
