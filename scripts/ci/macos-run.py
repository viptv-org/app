"""Answer for jobs that need a macOS runner without holding a runner while they wait.

--sweep is one short pass that re-queues the jobs GitHub never gave a runner: for the newest push to each branch and for
the head of every open pull request, unless another check of that commit failed. The newest edge commit lets older edge
runs finish first; the app gate re-queues the commit it tests. A pull request's simulator job that failed before its
BUILD_STEP (checkout, toolchain or cache setup) says nothing about the commit, so it is re-queued too, within the run's
first two attempts. A pull request is held back for at most 30 minutes while an edge run is queued for a runner or just
lost its turn. The pass also re-runs the app checks of pushes whose simulator run has succeeded since.
--check-result passes on a pull request once its simulator job is among the commit's checks, and on any other event only
when the commit has a successful simulator run.
A push to main needs the iOS simulator only when the commit has no successful simulator run or its Kotlin/Native cache is missing.
"""
import argparse
from datetime import datetime
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import time

NOT_ACQUIRED = 'was not acquired by Runner'
EVICTED = 'higher priority waiting request'
PULL_REQUEST_HOLDBACK = 30 * 60
EDGE_TURNOVER = 10 * 60
SIMULATOR = 'ios-simulator.yml'
PLATFORMS = 'platform-builds.yml'
APP_CHECKS = 'app-checks.yml'
KONAN_CACHE_PREFIX = 'konan-ios-macOS-'
GRADLE_FILES = ('build.gradle.kts', 'composeApp/build.gradle.kts')
SIMULATOR_JOB = 'iOS simulator app and tests'
BUILD_STEP = 'Build iOS simulator app'
WAIT_JOB = 'wait for the iOS simulator run'
SUMMARY_JOB = 'app checks'
FAILED = ('failure', 'timed_out')
SETUP_ATTEMPTS = 2

PULL_REQUEST_CHECKS = '''query($owner: String!, $name: String!) {
  repository(owner: $owner, name: $name) {
    pullRequests(states: OPEN, first: 100, orderBy: {field: UPDATED_AT, direction: DESC}) {
      nodes { commits(last: 1) { nodes { commit { statusCheckRollup { contexts(first: 100) { nodes {
        ... on CheckRun { databaseId name conclusion completedAt checkSuite { conclusion workflowRun { databaseId url } } }
      } } } } } } }
    }
  }
}'''


class GitHub:
    def __init__(self, repo):
        self.repo = repo

    def gh(self, *arguments):
        result = subprocess.run(['gh', 'api', *arguments], capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise OSError(result.stderr.strip())
        return json.loads(result.stdout or '{}')

    def call(self, path, *flags):
        return self.gh(f'repos/{self.repo}/{path}', *flags)

    def runs(self, workflow, **filters):
        query = '&'.join(f'{name}={value}' for name, value in filters.items())
        found = self.call(f'actions/workflows/{workflow}/runs?{query}&per_page=100')['workflow_runs']
        return sorted(found, key=lambda run: run['id'], reverse=True)

    def commit_runs(self, workflow, sha):
        return [run for run in self.runs(workflow, head_sha=sha) if run['head_sha'] == sha]

    def pull_request_checks(self):
        """The check runs on the head of each open pull request."""
        owner, name = self.repo.split('/')
        found = self.gh('graphql', '-f', f'query={PULL_REQUEST_CHECKS}', '-f', f'owner={owner}', '-f', f'name={name}')
        commits = [pull['commits']['nodes'][0]['commit'] for pull in found['data']['repository']['pullRequests']['nodes']]
        return [[check for check in commit['statusCheckRollup']['contexts']['nodes'] if check]
                for commit in commits if commit['statusCheckRollup']]

    def caches(self, prefix):
        return self.call(f'actions/caches?key={prefix}&per_page=100')['actions_caches']

    def run(self, run_id):
        return self.call(f'actions/runs/{run_id}')

    def jobs(self, run_id):
        return self.call(f'actions/runs/{run_id}/jobs?filter=latest&per_page=100')['jobs']

    def messages(self, job_id):
        return [note['message'] or '' for note in self.call(f'check-runs/{job_id}/annotations')]

    def requeue(self, run_id, job_id):
        self.call(f'actions/jobs/{job_id}/rerun' if job_id else f'actions/runs/{run_id}/rerun', '-X', 'POST')

    def force_cancel(self, run_id):
        self.call(f'actions/runs/{run_id}/force-cancel', '-X', 'POST')


def workflow_name(run):
    return run['path'].split('@')[0].rsplit('/', 1)[-1]


def konan_cache_hash(root='.'):
    digests = [hashlib.sha256((Path(root) / name).read_bytes()).hexdigest() for name in GRADLE_FILES]
    return hashlib.sha256('\n'.join(digests).encode()).hexdigest()


def successful_run(github, workflow, sha):
    for run in github.commit_runs(workflow, sha):
        if run['event'] != 'pull_request' and run['conclusion'] == 'success' and any(
                job['name'] == SIMULATOR_JOB and job['conclusion'] == 'success' for job in github.jobs(run['id'])):
            return True
    return False


def konan_cache_exists(github, digest):
    return any(cache['key'].startswith(KONAN_CACHE_PREFIX) and cache['key'].endswith(f'-{digest}')
               for cache in github.caches(KONAN_CACHE_PREFIX))


def main_run_needed(github, workflow, sha, root='.'):
    return not successful_run(github, workflow, sha) or not konan_cache_exists(github, konan_cache_hash(root))


def lost_job(run, jobs, messages):
    """The id of a job to re-queue, 0 for a run evicted before it had jobs, None when nothing was lost."""
    if run['conclusion'] == 'cancelled' and not jobs:
        return 0
    for job in jobs:
        if job['conclusion'] != 'cancelled':
            continue
        notes = messages(job['id'])
        unstarted = not job['steps'] and any(NOT_ACQUIRED in note for note in notes)
        if unstarted or any(EVICTED in note for note in notes):
            return job['id']
    return None


def retrying(action, sleep, attempts=8):
    for attempt in range(attempts):
        try:
            return action()
        except (OSError, ValueError, subprocess.TimeoutExpired) as error:
            print(f'GitHub API: {error}', flush=True)
            if attempt == attempts - 1:
                raise
            sleep(30)


def siblings(github, run):
    """Runs of the same workflow for other commits of the same pull request branch."""
    if run['event'] != 'pull_request':
        return []
    return [other for other in github.runs(workflow_name(run), event=run['event'])
            if other['head_branch'] == run['head_branch'] and other['head_sha'] != run['head_sha']
            and (other['head_repository'] or {}).get('id') == (run['head_repository'] or {}).get('id')]


def end_replaced(github, run_id):
    try:
        for other in siblings(github, github.run(run_id)):
            if other['id'] < run_id and other['status'] != 'completed':
                print(f"Ending replaced run {other['html_url']}", flush=True)
                github.force_cancel(other['id'])
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f'::warning::Replaced runs may still hold a runner: {error}', flush=True)


def seconds(stamp):
    return datetime.fromisoformat(stamp.replace('Z', '+00:00')).timestamp()


def ended_lately(run, now):
    return run['conclusion'] == 'failure' and now - seconds(run['updated_at']) < EDGE_TURNOVER


def setup_failure(jobs):
    """The simulator job of a failed run when it failed before BUILD_STEP, within the run's first SETUP_ATTEMPTS attempts.

    GitHub lists every step the job reached, the failing one and the later ones as 'skipped', so a job that got as far as
    its build step lists it concluded. A job that does not list BUILD_STEP at all (it was renamed) is left alone.
    """
    for job in jobs:
        if job.get('name') != SIMULATOR_JOB or job.get('conclusion') not in FAILED:
            continue
        if (job.get('run_attempt') or 1) > SETUP_ATTEMPTS:
            return None
        build = next((step for step in job.get('steps') or [] if step.get('name') == BUILD_STEP), None)
        if build is None or build.get('conclusion') not in (None, 'skipped'):
            return None
        return job
    return None


def broken(checks):
    return any((check['conclusion'] or '').lower() in FAILED and check['name'] not in (WAIT_JOB, SUMMARY_JOB) for check in checks)


def newest_pushes(runs):
    newest = {}
    for run in runs:
        newest.setdefault(run['head_branch'], run)
    return list(newest.values())


class Sweep:
    def __init__(self, github, now):
        self.github, self.now, self.requeued = github, now, []

    def each(self, items, action):
        for item in items:
            try:
                action(item)
            except (OSError, ValueError, subprocess.TimeoutExpired) as error:
                print(f'::warning::Left for the next pass: {error}', flush=True)

    def requeue(self, run):
        lost = lost_job(run, self.github.jobs(run['id']), self.github.messages)
        if lost is not None:
            print(f"No runner picked up {run['html_url']}; re-queueing it.", flush=True)
            self.github.requeue(run['id'], lost)
            self.requeued.append(run['id'])

    def requeue_simulator_push(self, run):
        if run['status'] != 'completed' or run['conclusion'] == 'success':
            return
        older = [other for other in self.edge if other['id'] < run['id'] and run['head_branch'] == 'edge']
        if any(other['status'] != 'completed' or ended_lately(other, self.now) for other in older):
            print(f"Holding {run['html_url']} until older edge runs finish.", flush=True)
            return
        for checks in self.failed_checks:
            if checks['head_sha'] == run['head_sha'] and broken(self.github.jobs(checks['id'])):
                return
        self.requeue(run)

    def requeue_platforms_push(self, run):
        if run['conclusion'] == 'failure':
            self.requeue(run)

    def requeue_pull_request(self, checks):
        latest = {check['name']: check for check in sorted(checks, key=lambda check: check['databaseId'])}
        simulator = latest.get(SIMULATOR_JOB)
        others = [check for check in latest.values() if check['name'] != SIMULATOR_JOB]
        if not simulator or broken(others):
            return
        suite = simulator['checkSuite']
        run = {'id': suite['workflowRun']['databaseId'], 'html_url': suite['workflowRun']['url'], 'conclusion': (suite['conclusion'] or '').lower()}
        conclusion = (simulator['conclusion'] or '').lower()
        if conclusion == 'cancelled':
            failed = None
        elif conclusion in FAILED:
            failed = setup_failure(self.github.jobs(run['id']))
            if failed is None:
                return
        else:
            return
        if self.edge_waits and self.now - seconds(simulator['completedAt']) < PULL_REQUEST_HOLDBACK:
            print(f"Holding {run['html_url']} while an edge run has no runner, for at most {PULL_REQUEST_HOLDBACK // 60} minutes.", flush=True)
            return
        if failed is None:
            self.requeue(run)
        else:
            self.requeue_setup_failure(run, failed)

    def requeue_setup_failure(self, run, job):
        print(f"{job['name']} of {run['html_url']} failed before {BUILD_STEP}; re-queueing it.", flush=True)
        self.github.requeue(run['id'], job['id'])
        self.requeued.append(run['id'])

    def rerun_wait(self, checks):
        for job in self.github.jobs(checks['id']):
            if job['name'] == WAIT_JOB and job['conclusion'] == 'failure' and successful_run(self.github, SIMULATOR, checks['head_sha']):
                print(f"The simulator run for {checks['html_url']} succeeded; re-running its wait.", flush=True)
                self.github.requeue(checks['id'], job['id'])

    def run(self):
        pushes = self.github.runs(SIMULATOR, event='push')
        self.edge = [run for run in pushes if run['head_branch'] == 'edge']
        self.failed_checks = [run for run in self.github.runs(APP_CHECKS, status='failure') if run['event'] != 'pull_request']
        self.each(newest_pushes(pushes), self.requeue_simulator_push)
        self.edge_waits = any(run['id'] in self.requeued or run['status'] not in ('completed', 'in_progress')
                              or ended_lately(run, self.now) for run in self.edge)
        self.each(newest_pushes(self.github.runs(PLATFORMS, event='push')), self.requeue_platforms_push)
        self.each(self.github.pull_request_checks(), self.requeue_pull_request)
        passed = {run['head_sha'] for run in self.github.runs(SIMULATOR, status='success')}
        self.each([checks for checks in self.failed_checks if checks['head_sha'] in passed][:10], self.rerun_wait)


def listed(github, sha):
    """Whether the simulator job of the newest pull request run for this commit is among its checks."""
    runs = [run for run in github.commit_runs(SIMULATOR, sha) if run['event'] == 'pull_request']
    return bool(runs) and any(job['name'] == SIMULATOR_JOB and job['conclusion'] != 'skipped' for job in github.jobs(runs[0]['id']))


def missing_result(github, event, sha, sleep=time.sleep):
    """Return None when app checks may pass, otherwise why not."""
    if event == 'pull_request':
        for _ in range(20):
            if retrying(lambda: listed(github, sha), sleep):
                return None
            sleep(30)
        return f'No simulator job appeared among the checks of {sha}. Nothing in this change failed; re-run this job.'
    if retrying(lambda: successful_run(github, SIMULATOR, sha), sleep):
        return None
    return f'No successful simulator run for {sha} yet. This job runs again when there is one.'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo')
    parser.add_argument('--run-id', type=int)
    parser.add_argument('--workflow')
    parser.add_argument('--event')
    parser.add_argument('--sha')
    parser.add_argument('--sweep', action='store_true')
    parser.add_argument('--check-result', action='store_true')
    parser.add_argument('--end-replaced', action='store_true')
    parser.add_argument('--main-run-needed', action='store_true')
    parser.add_argument('--konan-cache-hash', action='store_true')
    parser.add_argument('--root', default='.')
    parser.add_argument('--out')
    args = parser.parse_args()
    if args.konan_cache_hash:
        print(konan_cache_hash(args.root))
        return
    github = GitHub(args.repo)
    if args.main_run_needed:
        needed = retrying(lambda: main_run_needed(github, args.workflow, args.sha, args.root), time.sleep)
        line = f"run={'true' if needed else 'false'}\n"
        if args.out:
            with open(args.out, 'a') as handle:
                handle.write(line)
        else:
            print(line.strip())
        return
    if args.end_replaced:
        return end_replaced(github, args.run_id)
    if args.sweep:
        return Sweep(github, time.time()).run()
    if not args.check_result:
        parser.error('nothing to do')
    problem = missing_result(github, args.event, args.sha)
    if problem:
        print(f'::error::{problem}')
        sys.exit(1)


if __name__ == '__main__':
    main()
