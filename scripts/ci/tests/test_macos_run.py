from datetime import datetime, timezone
import importlib.util
from pathlib import Path
import re
import subprocess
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
NOW = 1_800_000_000
MINUTE = 60
DAY = 24 * 60 * MINUTE
# The simulator job's steps, as GitHub lists them for a run that went all the way.
SIMULATOR_STEPS = [
    ('Set up job', 'success'), ('Run actions/checkout@v7', 'success'), ('Install Java', 'success'),
    ('Run gradle/actions/setup-gradle@v4', 'success'), ('Run actions/setup-python@v7', 'success'),
    ('Compute the Kotlin/Native cache hash', 'success'),
    ('Restore Kotlin/Native and its compiled dependency caches', 'success'),
    ('Build iOS simulator app', 'success'), ("Check the built app's Info.plist", 'success'),
    ('Save Kotlin/Native and its compiled dependency caches', 'skipped'), ('Upload simulator app', 'success'),
    ('Run iOS simulator tests', 'success'), ('Upload iOS test results', 'success'),
    ('Check whether the iOS shell or its capture changed', 'success'),
    ('Launch simulator app and capture screenshots', 'success'), ('Capture the iPad screenshots', 'skipped'),
    ('Upload simulator screenshot', 'success'), ('Post Run actions/setup-python@v7', 'success'),
    ('Post Run gradle/actions/setup-gradle@v4', 'success'), ('Post Run actions/checkout@v7', 'success'),
    ('Complete job', 'success'),
]


def simulator_steps(failed, conclusion='failure'):
    """The job's steps when it stopped at <failed>: the later ones are skipped, as GitHub lists them."""
    stopped = [name for name, _ in SIMULATOR_STEPS].index(failed) + 1
    return [{'number': number, 'name': name, 'conclusion': conclusion if number == stopped else 'skipped' if number > stopped else found}
            for number, (name, found) in enumerate(SIMULATOR_STEPS, 1)]


SETUP_FAILED = simulator_steps('Run actions/checkout@v7')
TESTS_FAILED = simulator_steps('Run iOS simulator tests')
TESTS_HUNG = simulator_steps('Run iOS simulator tests', 'cancelled')


def stamp(age):
    return datetime.fromtimestamp(NOW - age, timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')


def job(job_id, name=macos.SIMULATOR_JOB, conclusion='success', notes=(), steps=0, attempt=1):
    return {'id': job_id, 'name': name, 'conclusion': conclusion, 'run_attempt': attempt, 'notes': list(notes),
            'steps': list(steps) if isinstance(steps, list) else [{}] * steps}


def push(run_id, state, branch='edge', sha=None, age=60 * MINUTE, event='push'):
    """A push run in one of these states: queued, pending, running, green, red, lost, evicted, unborn (cancelled before it had jobs), stopped."""
    status = {'queued': 'queued', 'pending': 'pending', 'running': 'in_progress'}.get(state, 'completed')
    conclusion = {'green': 'success', 'red': 'failure', 'lost': 'failure', 'evicted': 'cancelled', 'unborn': 'cancelled', 'stopped': 'cancelled'}.get(state)
    jobs = {
        'green': [job(run_id * 10, steps=9)], 'red': [job(run_id * 10, conclusion='failure', steps=9)],
        'lost': [job(run_id * 10, conclusion='cancelled', notes=LOST)], 'evicted': [job(run_id * 10, conclusion='cancelled', notes=EVICTED)],
        'stopped': [job(run_id * 10, conclusion='cancelled', notes=HUMAN)],
    }.get(state, [])
    return {'id': run_id, 'status': status, 'conclusion': conclusion, 'event': event, 'head_branch': branch, 'head_sha': sha or f'sha{run_id}',
            'updated_at': stamp(age), 'html_url': f'https://example.test/{run_id}', 'jobs': jobs}


def app_checks(run_id, sha, wait='failure', other='success', event='push'):
    jobs = [job(run_id * 10, 'desktop test shard 0', other), job(run_id * 10 + 1, macos.WAIT_JOB, wait), job(run_id * 10 + 2, macos.SUMMARY_JOB, 'failure')]
    return {'id': run_id, 'status': 'completed', 'conclusion': 'failure', 'event': event, 'head_branch': 'edge', 'head_sha': sha,
            'updated_at': stamp(60 * MINUTE), 'html_url': f'https://example.test/{run_id}', 'jobs': jobs}


def pull_request(run_id, conclusion='CANCELLED', notes=LOST, age=60 * MINUTE, steps=0, others=(), listed=True, attempt=1):
    """The checks on a pull request's head whose simulator run is run_id; others are (check id, name, conclusion)."""
    suite = {'conclusion': 'FAILURE', 'workflowRun': {'databaseId': run_id, 'url': f'https://example.test/{run_id}'}}
    simulator = {'databaseId': run_id * 10, 'name': macos.SIMULATOR_JOB, 'conclusion': conclusion,
                 'completedAt': stamp(age) if conclusion else None, 'checkSuite': suite,
                 'jobs': [job(run_id * 10, conclusion=conclusion and conclusion.lower(), notes=notes, steps=steps, attempt=attempt)]}
    checks = [{'databaseId': check_id, 'name': name, 'conclusion': found, 'completedAt': None, 'checkSuite': suite} for check_id, name, found in others]
    return checks + ([simulator] if listed else [])


class FakeGitHub:
    def __init__(self, simulator=(), platforms=(), checks=(), pulls=(), refuse=(), broken=()):
        self.by_workflow = {macos.SIMULATOR: list(simulator), macos.PLATFORMS: list(platforms), macos.APP_CHECKS: list(checks)}
        self.pulls, self.refuse, self.broken, self.calls, self.requeued = list(pulls), refuse, broken, 0, []

    def answer(self, name, value):
        self.calls += 1
        if name in self.broken:
            raise OSError('HTTP 502')
        return value

    def runs(self, workflow, **filters):
        found = [run for run in self.by_workflow[workflow] if run['event'] == filters.get('event', run['event'])
                 and run['head_sha'] == filters.get('head_sha', run['head_sha']) and run['conclusion'] == filters.get('status', run['conclusion'])]
        return self.answer(workflow, sorted(found, key=lambda run: run['id'], reverse=True))

    def commit_runs(self, workflow, sha):
        return self.runs(workflow, head_sha=sha)

    def pull_request_checks(self):
        return self.answer('graphql', self.pulls)

    def every_job(self):
        for runs in self.by_workflow.values():
            for run in runs:
                yield from ((run['id'], found) for found in run['jobs'])
        for checks in self.pulls:
            for check in checks:
                yield from ((check['checkSuite']['workflowRun']['databaseId'], found) for found in check.get('jobs', []))

    def jobs(self, run_id):
        return self.answer(run_id, [found for owner, found in self.every_job() if owner == run_id])

    def messages(self, job_id):
        return self.answer(job_id, next(found['notes'] for _, found in self.every_job() if found['id'] == job_id))

    def requeue(self, run_id, job_id):
        self.calls += 1
        if run_id in self.refuse:
            raise OSError('HTTP 403')
        self.requeued.append((run_id, job_id))


def sweep(**state):
    github = FakeGitHub(**state)
    macos.Sweep(github, NOW).run()
    return github.requeued


class SweepPushTest(unittest.TestCase):
    def test_the_newest_push_that_never_got_a_runner_is_requeued(self):
        for state, target in (('lost', 70), ('evicted', 70), ('unborn', 0)):
            for branch in ('edge', 'main'):
                with self.subTest(state=state, branch=branch):
                    self.assertEqual([(7, target)], sweep(simulator=[push(7, state, branch), push(6, 'green', branch)]))

    def test_unfinished_green_red_and_cancelled_pushes_are_left_alone(self):
        for state in ('queued', 'pending', 'running', 'green', 'red', 'stopped'):
            with self.subTest(state):
                self.assertEqual([], sweep(simulator=[push(7, state)], platforms=[push(8, state, 'main')]))

    def test_a_job_that_had_started_is_no_lost_job(self):
        run = push(7, 'lost')
        run['jobs'][0]['steps'] = [{}] * 3
        self.assertEqual([], sweep(simulator=[run]))

    def test_the_newest_edge_commit_waits_for_older_edge_runs(self):
        for older in ('queued', 'pending', 'running'):
            with self.subTest(older):
                self.assertEqual([], sweep(simulator=[push(7, 'lost'), push(5, older)]))
        self.assertEqual([], sweep(simulator=[push(7, 'lost'), push(5, 'lost', age=macos.EDGE_TURNOVER - 1)]))
        self.assertEqual([(7, 70)], sweep(simulator=[push(7, 'lost'), push(5, 'lost', age=macos.EDGE_TURNOVER)]))

    def test_older_edge_commits_and_runs_of_main_are_not_requeued_by_the_way(self):
        self.assertEqual([], sweep(simulator=[push(7, 'queued'), push(5, 'lost'), push(4, 'evicted')]))
        self.assertEqual([(6, 60)], sweep(simulator=[push(6, 'lost', 'main'), push(5, 'queued')]))

    def test_a_commit_whose_other_checks_failed_does_not_take_a_macos_runner(self):
        lost = push(7, 'lost', sha='abc')
        self.assertEqual([], sweep(simulator=[lost], checks=[app_checks(20, 'abc', wait='skipped', other='failure')]))
        self.assertEqual([(7, 70)], sweep(simulator=[lost], checks=[app_checks(20, 'abc')]))
        self.assertEqual([(7, 70)], sweep(simulator=[lost], checks=[app_checks(20, 'other', wait='skipped', other='failure')]))

    def test_desktop_builds_are_requeued_for_the_newest_push_of_each_branch(self):
        runs = [push(9, 'lost', 'main'), push(8, 'lost', 'main'), push(7, 'lost', 'experiment/kmp-v2')]
        self.assertEqual([(9, 90), (7, 70)], sweep(platforms=runs))
        self.assertEqual([], sweep(platforms=[push(9, 'evicted', 'main')]))


class SweepPullRequestTest(unittest.TestCase):
    def test_a_lost_job_is_requeued_however_long_ago_it_was_lost(self):
        for age in (0, 60 * MINUTE, 20 * DAY):
            with self.subTest(age):
                self.assertEqual([(7, 70)], sweep(pulls=[pull_request(7, age=age)]))

    def test_unfinished_passed_failed_and_cancelled_jobs_are_left_alone(self):
        for conclusion, notes, steps in ((None, (), 0), ('SUCCESS', (), 9), ('SKIPPED', (), 0), ('FAILURE', (), 9),
                                         ('CANCELLED', HUMAN, 0), ('CANCELLED', HUMAN, 9), ('CANCELLED', [CAPACITY], 0), ('CANCELLED', LOST, 3)):
            with self.subTest(conclusion=conclusion, notes=notes):
                self.assertEqual([], sweep(pulls=[pull_request(7, conclusion, notes, steps=steps)]))
        self.assertEqual([], sweep(pulls=[pull_request(7, listed=False, others=[(1, 'desktop test shard 0', 'SUCCESS')])]))

    def test_a_job_that_failed_before_its_build_step_is_requeued_within_two_attempts(self):
        for attempt in (1, 2):
            with self.subTest(attempt):
                self.assertEqual([(7, 70)], sweep(pulls=[pull_request(7, 'FAILURE', (), steps=SETUP_FAILED, attempt=attempt)]))
        self.assertGreater(len(SETUP_FAILED), 1)
        self.assertEqual('skipped', next(step['conclusion'] for step in SETUP_FAILED if step['name'] == macos.BUILD_STEP))

    def test_a_setup_failure_on_a_third_attempt_is_left_alone(self):
        self.assertEqual([], sweep(pulls=[pull_request(7, 'FAILURE', (), steps=SETUP_FAILED, attempt=3)]))

    def test_a_failure_or_timeout_at_or_after_the_build_step_is_left_alone(self):
        for conclusion, steps in (('FAILURE', TESTS_FAILED), ('TIMED_OUT', TESTS_HUNG),
                                  ('FAILURE', simulator_steps('Build iOS simulator app')),
                                  ('FAILURE', [{'number': 1, 'name': 'Set up job', 'conclusion': 'success'},
                                               {'number': 2, 'name': 'Check out the sources', 'conclusion': 'failure'}]),
                                  ('FAILURE', [])):
            with self.subTest(conclusion=conclusion, steps=steps):
                self.assertEqual([], sweep(pulls=[pull_request(7, conclusion, (), steps=steps)]))

    def test_a_setup_failure_waits_for_another_failed_check_and_for_an_edge_run_without_a_runner(self):
        self.assertEqual([], sweep(pulls=[pull_request(7, 'FAILURE', (), steps=SETUP_FAILED,
                                                       others=[(1, 'desktop test shard 0', 'FAILURE')])]))
        self.assertEqual([], sweep(simulator=[push(9, 'queued')],
                                   pulls=[pull_request(7, 'FAILURE', (), steps=SETUP_FAILED, age=0)]))

    def test_the_simulator_workflow_still_has_the_build_step(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        self.assertIn(f'- name: {macos.BUILD_STEP}', workflow)

    def test_a_pull_request_with_another_failed_check_does_not_take_a_macos_runner(self):
        for failed in ('FAILURE', 'TIMED_OUT'):
            self.assertEqual([], sweep(pulls=[pull_request(7, others=[(1, 'desktop test shard 0', failed)])]))
        rerun = [(1, 'desktop test shard 0', 'FAILURE'), (2, 'desktop test shard 0', None)]
        waits = [(3, macos.WAIT_JOB, 'FAILURE'), (4, macos.SUMMARY_JOB, 'FAILURE')]
        for others in (rerun, rerun[::-1], waits):
            with self.subTest(others):
                self.assertEqual([(7, 70)], sweep(pulls=[pull_request(7, others=others)]))

    def test_only_the_newest_run_of_a_commit_counts(self):
        older, newer = pull_request(7), pull_request(8, 'SUCCESS', ())
        for checks in (older + newer, newer + older):
            self.assertEqual([], sweep(pulls=[checks]))

    def held(self, edge, age=0):
        return sweep(simulator=edge, pulls=[pull_request(70, age=age)]) == []

    def test_a_pull_request_is_held_for_at_most_30_minutes_while_an_edge_run_has_no_runner(self):
        for state in ('queued', 'pending'):
            with self.subTest(state):
                self.assertTrue(self.held([push(7, state)]))
                self.assertTrue(self.held([push(7, state)], macos.PULL_REQUEST_HOLDBACK - 1))
                self.assertFalse(self.held([push(7, state)], macos.PULL_REQUEST_HOLDBACK))
        self.assertEqual(30 * MINUTE, macos.PULL_REQUEST_HOLDBACK)

    def test_an_edge_run_that_is_about_to_be_requeued_goes_before_a_pull_request(self):
        self.assertEqual([(7, 70)], sweep(simulator=[push(7, 'lost')], pulls=[pull_request(60, age=0)]))
        self.assertTrue(self.held([push(9, 'running'), push(7, 'lost', age=MINUTE)]))

    def test_other_edge_runs_and_main_do_not_hold_a_pull_request(self):
        for name, runs in {'running': [push(7, 'running')], 'green': [push(7, 'green', age=0)], 'red': [push(7, 'red')],
                           'cancelled': [push(7, 'stopped', age=0)], 'evicted': [push(8, 'running'), push(7, 'evicted', age=0)],
                           'lost and passed over': [push(8, 'running'), push(7, 'lost')], 'main': [push(7, 'queued', 'main')], 'none': []}.items():
            with self.subTest(name):
                self.assertFalse(self.held(runs))


class SweepWaitTest(unittest.TestCase):
    def test_app_checks_run_their_wait_again_once_the_simulator_succeeded(self):
        for event in ('push', 'workflow_dispatch'):
            with self.subTest(event):
                self.assertEqual([(20, 201)], sweep(simulator=[push(7, 'green', sha='abc', event=event)], checks=[app_checks(20, 'abc', event=event)]))

    def test_app_checks_are_left_alone_without_a_success_for_their_commit(self):
        for state in ('queued', 'running', 'red', 'stopped'):
            with self.subTest(state):
                self.assertEqual([], sweep(simulator=[push(7, state, sha='abc'), push(6, 'green')], checks=[app_checks(20, 'abc')]))
        self.assertEqual([], sweep(simulator=[push(7, 'green', sha='abc', event='pull_request')], checks=[app_checks(20, 'abc')]))
        skipped = push(7, 'green', 'main', sha='abc')
        skipped['jobs'][0]['conclusion'] = 'skipped'
        self.assertEqual([], sweep(simulator=[skipped], checks=[app_checks(20, 'abc')]))

    def test_app_checks_whose_wait_did_not_fail_are_left_alone(self):
        green = push(7, 'green', sha='abc')
        for wait in ('success', 'skipped'):
            self.assertEqual([], sweep(simulator=[green], checks=[app_checks(20, 'abc', wait=wait, other='failure')]))
        self.assertEqual([], sweep(simulator=[green], checks=[app_checks(20, 'abc', event='pull_request')]))

    def test_a_pass_answers_the_newest_ten_commits(self):
        green = [push(run_id, 'green', sha=f'sha{run_id}') for run_id in range(1, 13)]
        answered = sweep(simulator=green, checks=[app_checks(100 + run_id, f'sha{run_id}') for run_id in range(1, 13)])
        self.assertEqual([run_id for run_id in range(112, 102, -1)], [run_id for run_id, _ in answered])


class SweepRunTest(unittest.TestCase):
    def test_one_refused_or_unreadable_run_does_not_stop_the_others(self):
        state = dict(platforms=[push(9, 'lost', 'main')], pulls=[pull_request(7), pull_request(8)])
        self.assertEqual([(9, 90), (8, 80)], sweep(refuse=(7,), **state))
        self.assertEqual([(7, 70), (8, 80)], sweep(broken=(9,), **state))

    def test_a_pass_that_cannot_list_the_runs_fails(self):
        for listing in (macos.SIMULATOR, macos.APP_CHECKS, macos.PLATFORMS, 'graphql'):
            with self.subTest(listing), self.assertRaises(OSError):
                sweep(broken=(listing,))

    def test_an_hour_of_passes_stays_below_the_hourly_limit_of_the_repository_token(self):
        held = FakeGitHub(simulator=[push(run_id, 'queued') for run_id in (900, 901)], pulls=[pull_request(run_id, age=0) for run_id in range(1, 31)])
        lost = FakeGitHub(simulator=[push(900, 'lost')], pulls=[pull_request(run_id) for run_id in range(1, 13)],
                          checks=[app_checks(run_id, f'sha{run_id}') for run_id in range(600, 612)])
        for github in (held, lost):
            macos.Sweep(github, NOW).run()
        self.assertEqual([], held.requeued)
        self.assertEqual(13, len(lost.requeued))
        self.assertLessEqual(held.calls * 40, 250)
        self.assertLessEqual(held.calls * 40 + lost.calls * 4, 500)


class CheckResultTest(unittest.TestCase):
    def missing(self, event, *runs, broken=(), tick=None):
        github, self.waited = FakeGitHub(simulator=runs, broken=broken), 0

        def sleep(seconds):
            self.waited += seconds
            if tick:
                tick(github)
        return macos.missing_result(github, event, 'abc', sleep)

    def test_a_push_passes_only_with_a_successful_simulator_run_and_never_waits(self):
        for event in ('push', 'workflow_dispatch'):
            self.assertIsNone(self.missing(event, push(7, 'green', sha='abc')))
            self.assertIsNone(self.missing(event, push(8, 'red', 'main', sha='abc'), push(7, 'green', sha='abc')))
            for state in ('queued', 'pending', 'running', 'red', 'lost', 'evicted', 'unborn', 'stopped'):
                with self.subTest(event=event, state=state):
                    self.assertIn('No successful simulator run', self.missing(event, push(7, state, sha='abc')))
                    self.assertEqual(0, self.waited)
            self.assertIsNotNone(self.missing(event))
            self.assertIsNotNone(self.missing(event, push(7, 'green', sha='other')))
            self.assertIsNotNone(self.missing(event, push(7, 'green', sha='abc', event='pull_request')))

    def test_a_pull_request_passes_once_its_simulator_job_is_a_check_of_the_commit(self):
        for state in ('green', 'red', 'lost', 'stopped'):
            with self.subTest(state):
                self.assertIsNone(self.missing('pull_request', push(7, state, sha='abc', event='pull_request')))
        queued = push(7, 'queued', sha='abc', event='pull_request')
        queued['jobs'] = [job(70, conclusion=None)]
        self.assertIsNone(self.missing('pull_request', queued))
        self.assertEqual(0, self.waited)

    def test_a_pull_request_without_that_job_does_not_pass(self):
        skipped = push(7, 'green', sha='abc', event='pull_request')
        skipped['jobs'] = [job(70, conclusion='skipped')]
        undecided = push(7, 'running', sha='abc', event='pull_request')
        undecided['jobs'] = [job(70, 'decide whether a simulator run is needed', None)]
        older = push(6, 'green', sha='abc', event='pull_request')
        for name, runs in {'none': [], 'skipped': [skipped], 'undecided': [undecided], 'undecided again': [undecided, older],
                           'a push': [push(7, 'green', sha='abc')], 'another commit': [push(7, 'green', event='pull_request')]}.items():
            with self.subTest(name):
                self.assertIn('No simulator job appeared', self.missing('pull_request', *runs))
                self.assertLessEqual(self.waited, 10 * MINUTE)

    def test_a_pull_request_waits_for_the_job_to_appear(self):
        def appear(github):
            github.by_workflow[macos.SIMULATOR] = [push(7, 'lost', sha='abc', event='pull_request')]
        self.assertIsNone(self.missing('pull_request', tick=appear))
        self.assertEqual(30, self.waited)

    def test_an_unreadable_answer_never_passes(self):
        for event in ('push', 'pull_request'):
            with self.subTest(event), self.assertRaises(OSError):
                self.missing(event, push(7, 'green', sha='abc', event=event), broken=(macos.SIMULATOR,))


class GitHubTest(unittest.TestCase):
    def test_pull_request_checks_drop_commits_and_contexts_without_check_runs(self):
        def node(rollup):
            return {'commits': {'nodes': [{'commit': {'statusCheckRollup': rollup}}]}}
        github, asked = macos.GitHub('owner/app'), []
        reply = {'data': {'repository': {'pullRequests': {'nodes': [node(None), node({'contexts': {'nodes': [{}, {'name': 'a'}]}})]}}}}
        github.gh = lambda *arguments: asked.append(arguments) or reply
        self.assertEqual([[{'name': 'a'}]], github.pull_request_checks())
        self.assertIn('owner=owner', asked[0])
        self.assertIn('name=app', asked[0])

    def test_a_requeue_names_the_job_or_the_whole_run(self):
        github, asked = macos.GitHub('owner/app'), []
        github.gh = lambda *arguments: asked.append(arguments)
        github.requeue(7, 70)
        github.requeue(7, 0)
        self.assertEqual([('repos/owner/app/actions/jobs/70/rerun', '-X', 'POST'), ('repos/owner/app/actions/runs/7/rerun', '-X', 'POST')], asked)


def gate_run(run_id, sha='abc', conclusion='success', job='success'):
    return {'id': run_id, 'head_sha': sha, 'event': 'push', 'conclusion': conclusion, 'job': job}


def simulator_job(run_id, conclusion='success'):
    return {'id': run_id * 10, 'name': macos.SIMULATOR_JOB, 'status': 'completed', 'conclusion': conclusion}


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


def sibling(run_id, status='queued', sha='old', repository=1):
    return {'id': run_id, 'status': status, 'head_branch': 'topic', 'head_sha': sha, 'head_repository': {'id': repository}, 'html_url': f'https://example.test/{run_id}'}


class EndReplacedTest(unittest.TestCase):
    def ended(self, *runs, event='pull_request', error=None):
        github, ended = macos.GitHub('owner/app'), []

        def cancel(run_id):
            if error:
                raise error
            ended.append(run_id)
        github.run = lambda run_id: sibling(run_id, sha='new') | {'event': event, 'path': '.github/workflows/ios-simulator.yml'}
        github.runs, github.force_cancel = lambda workflow, **filters: list(runs), cancel
        macos.end_replaced(github, 5)
        return ended

    def test_only_older_unfinished_runs_of_other_commits_in_the_same_branch_end(self):
        self.assertEqual([4, 3], self.ended(
            sibling(6), sibling(5, sha='new'), sibling(4), sibling(3, 'in_progress'), sibling(2, 'completed'),
            sibling(1, sha='new'), sibling(0, repository=2), sibling(0) | {'head_branch': 'other'}))

    def test_pushes_are_left_alone_and_a_refusal_does_not_fail_the_run(self):
        self.assertEqual([], self.ended(sibling(4), event='push'))
        for error in (OSError('HTTP 403'), subprocess.TimeoutExpired('gh', 60)):
            self.assertEqual([], self.ended(sibling(4), error=error))


class WorkflowTest(unittest.TestCase):
    def text(self, name):
        return (ROOT / '.github/workflows' / name).read_text()

    def triggers(self, name):
        return re.search(r'^on:\n(.*?)^permissions:', self.text(name), re.M | re.S).group(1)

    def wait_job(self):
        return re.search(r'^  ios-simulator:\n(.*?)^  [a-z-]+:\n', self.text('app-checks.yml'), re.M | re.S).group(1)

    def test_the_simulator_runs_whenever_app_checks_asks_for_it(self):
        simulator, checks = self.triggers('ios-simulator.yml'), self.triggers('app-checks.yml')
        for trigger in ('  pull_request:\n    branches: [edge, main]\n', '  push:\n    branches: [edge, main]\n', '  workflow_dispatch:\n'):
            self.assertIn(trigger, simulator)
            self.assertIn(trigger, checks)
        self.assertNotIn('paths', simulator)
        self.assertNotIn('continue-on-error', self.text('ios-simulator.yml'))
        self.assertIn('--check-result --event "$EVENT" --sha "$HEAD_SHA"', self.wait_job())
        self.assertNotIn('continue-on-error', self.wait_job())

    def test_the_jobs_the_app_gate_looks_up_keep_their_names(self):
        self.assertEqual(('iOS simulator app and tests', 'wait for the iOS simulator run', 'app checks'), (macos.SIMULATOR_JOB, macos.WAIT_JOB, macos.SUMMARY_JOB))
        self.assertTrue(self.text('ios-simulator.yml').startswith('name: iOS simulator\n'))
        self.assertIn(f'    name: {macos.SIMULATOR_JOB}\n', self.text('ios-simulator.yml'))
        self.assertIn(f'    name: {macos.WAIT_JOB}\n', self.wait_job())
        self.assertIn(f'  checks:\n    name: {macos.SUMMARY_JOB}\n', self.text('app-checks.yml'))

    def test_a_push_to_main_decides_the_simulator_job_through_the_gate(self):
        simulator = self.text('ios-simulator.yml')
        self.assertIn("if: github.event_name == 'push' && github.ref == 'refs/heads/main'", simulator)
        self.assertIn('--main-run-needed', simulator)
        self.assertIn('needs: plan', simulator)
        self.assertIn("needs.plan.outputs.run != 'false'", simulator)
        self.assertIn("key: konan-ios-${{ runner.os }}-${{ runner.arch }}-${{ steps.konan-key.outputs.hash }}", simulator)
        self.assertIn('--konan-cache-hash', simulator)

    def test_a_stuck_macos_job_cannot_hold_a_pull_request_group(self):
        self.assertIsNone(re.search(r'runs-on:.*macos', self.text('app-checks.yml')))
        group = re.search(r'^concurrency:\n  group: (.+)\n(.*)', self.text('ios-simulator.yml'), re.M)
        self.assertIn("(github.event_name == 'pull_request' || github.run_attempt > 1) && github.run_id", group.group(1))
        self.assertNotIn('cancel-in-progress', self.text('ios-simulator.yml'))

    def test_each_push_has_its_own_checks_but_edge_shares_the_simulator_queue(self):
        checks = re.search(r'^concurrency:\n  group: (.+)\n  cancel-in-progress: (.+)\n', self.text('app-checks.yml'), re.M)
        self.assertEqual("app-checks-${{ github.event.pull_request.number || github.sha }}", checks.group(1))
        self.assertEqual("${{ github.event_name == 'pull_request' }}", checks.group(2))
        simulator = re.search(r'^concurrency:\n  group: (.+)\n', self.text('ios-simulator.yml'), re.M).group(1)
        self.assertNotIn('github.sha', simulator)

    def test_no_job_holds_a_runner_while_another_waits_for_macos(self):
        for job in (self.wait_job(), self.text('macos-requeue.yml')):
            self.assertLessEqual(int(re.search(r'timeout-minutes: (\d+)', job).group(1)), 15)
        used = [path.name for path in (ROOT / '.github/workflows').glob('*.yml') if re.search(r'macos-run\.py', path.read_text())]
        self.assertEqual(['app-checks.yml', 'ios-simulator.yml', 'macos-requeue.yml'], sorted(used))

    def test_a_manual_run_starts_the_simulator_once(self):
        self.assertIn("if: github.event_name == 'workflow_dispatch' && github.run_attempt == 1\n        run: gh workflow run ios-simulator.yml", self.wait_job())

    def test_every_macos_workflow_is_swept_after_its_runs_and_on_a_timer(self):
        named = {path.name for path in (ROOT / '.github/workflows').glob('*.yml') if re.search(r'^\s*(runs-on|os):.*macos', path.read_text(), re.M)}
        self.assertEqual({macos.SIMULATOR, macos.PLATFORMS}, named)
        names = ', '.join(re.match(r'name: (.+)', self.text(name)).group(1) for name in (macos.SIMULATOR, macos.PLATFORMS))
        requeue = self.text('macos-requeue.yml')
        self.assertIn(f'  workflow_run:\n    workflows: [{names}]\n    types: [completed]\n', requeue)
        self.assertRegex(requeue, r"  schedule:\n    - cron: '\d+-59/10 \* \* \* \*'\n")
        self.assertIn('--sweep', requeue)
        self.assertIn('    concurrency: macos-requeue\n', requeue)
        for permission in ('actions: write', 'checks: read', 'pull-requests: read'):
            self.assertIn(f'  {permission}\n', requeue)


if __name__ == '__main__':
    unittest.main()
