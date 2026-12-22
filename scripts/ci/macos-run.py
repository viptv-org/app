"""Follow a workflow run to its result, re-queueing jobs that GitHub never gave a runner, or end the runs it replaced.

A pull request is held back for at most 30 minutes while an edge run of the same workflow has no runner.
An edge commit waits for its turn: only the oldest edge commit whose app checks are unfinished re-queues a run.
A push to main needs the iOS simulator only when the commit has no successful simulator run or its Kotlin/Native cache is missing.
"""
import argparse
import hashlib
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path
import subprocess
import sys
import time

MAX_REQUEUES = 5
NOT_ACQUIRED = 'was not acquired by Runner'
EVICTED = 'higher priority waiting request'
PULL_REQUEST_HOLDBACK = 30 * 60
EDGE_RUN_STALE = 30 * 60
RUN_POLL = 60
HOLD_POLL = 120
APP_CHECKS = 'app-checks.yml'
QUEUED_FOR_RUNNER = ('queued',)
KONAN_CACHE_PREFIX = 'konan-ios-macOS-'
GRADLE_FILES = ('build.gradle.kts', 'composeApp/build.gradle.kts')
SIMULATOR_JOB = 'iOS simulator app and tests'


class GitHub:
    def __init__(self, repo):
        self.repo = repo

    def call(self, path, *flags):
        result = subprocess.run(['gh', 'api', f'repos/{self.repo}/{path}', *flags], capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise OSError(result.stderr.strip())
        return json.loads(result.stdout or '{}')

    def runs(self, workflow, event, branch, sha=''):
        query = f'actions/workflows/{workflow}/runs?event={event}&per_page=50' + (f'&head_sha={sha}' if sha else '')
        found = [run for run in self.call(query)['workflow_runs'] if run['head_branch'] == branch]
        return sorted(found, key=lambda run: run['id'], reverse=True)

    def commit_runs(self, workflow, sha):
        found = self.call(f'actions/workflows/{workflow}/runs?head_sha={sha}&per_page=100')['workflow_runs']
        return [run for run in found if run['head_sha'] == sha]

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
        if run['conclusion'] == 'success' and any(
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


def find(github, workflow, event, branch, sha, sleep, attempts=20):
    for _ in range(attempts):
        runs = retrying(lambda: github.runs(workflow, event, branch, sha), sleep)
        if runs:
            return runs[0]['id']
        sleep(30)
    raise SystemExit(f'::error::No {workflow} run appeared for {sha}.')


def siblings(github, run):
    """Runs of the same workflow for other commits of the same pull request branch."""
    if run['event'] != 'pull_request':
        return []
    found = github.runs(workflow_name(run), run['event'], run['head_branch'])
    return [other for other in found if other['head_sha'] != run['head_sha']
            and (other['head_repository'] or {}).get('id') == (run['head_repository'] or {}).get('id')]


def superseded(github, run):
    return any(other['id'] > run['id'] for other in siblings(github, run))


def recent(run, now):
    updated = run.get('updated_at')
    if not updated:
        return False
    return now - datetime.fromisoformat(updated.replace('Z', '+00:00')) <= timedelta(seconds=EDGE_RUN_STALE)


def waiting_for_runner(github, run_id, now):
    run = github.run(run_id)
    if run['status'] == 'completed':
        if run['conclusion'] == 'success' or not recent(run, now):
            return False
        return lost_job(run, github.jobs(run_id), github.messages) is not None
    return any(job['status'] in QUEUED_FOR_RUNNER for job in github.jobs(run_id))


def edge_waiting(github, run):
    now = datetime.now(timezone.utc)
    for other in github.runs(workflow_name(run), 'push', 'edge'):
        if other['id'] == run['id'] or other['head_branch'] != 'edge':
            continue
        if other['status'] == 'completed' and not recent(other, now):
            continue
        if waiting_for_runner(github, other['id'], now):
            return True
    return False


def older_edge_checks_unfinished(github, run):
    if run['event'] != 'push' or run['head_branch'] != 'edge':
        return False
    checks = github.runs(APP_CHECKS, 'push', 'edge')
    own = [check['id'] for check in checks if check['head_sha'] == run['head_sha']]
    return bool(own) and any(check['id'] < min(own) and check['status'] != 'completed' for check in checks)


def end_replaced(github, run_id):
    try:
        for other in siblings(github, github.run(run_id)):
            if other['id'] < run_id and other['status'] != 'completed':
                print(f"Ending replaced run {other['html_url']}", flush=True)
                github.force_cancel(other['id'])
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f'::warning::Replaced runs may still hold a runner: {error}', flush=True)


def accept_or_find(github, workflow, event, branch, sha, sleep, accept_existing=False):
    if accept_existing and retrying(lambda: successful_run(github, workflow, sha), sleep):
        return None
    return find(github, workflow, event, branch, sha, sleep)


def follow(github, run_id, deadline, sleep=time.sleep, clock=time.monotonic):
    """Return None when the run succeeds, otherwise why it did not."""
    requeues, attempt, held_attempt, held = 0, 0, None, None
    while clock() < deadline:
        run = retrying(lambda: github.run(run_id), sleep)
        if held_attempt != run['run_attempt']:
            held_attempt, held = run['run_attempt'], None
        if run['status'] != 'completed' or run['run_attempt'] <= attempt:
            sleep(RUN_POLL)
            continue
        if run['conclusion'] == 'success':
            return None
        lost = retrying(lambda: lost_job(run, github.jobs(run_id), github.messages), sleep)
        if lost is None:
            return f"{run['html_url']} finished as {run['conclusion']}."
        if retrying(lambda: superseded(github, run), sleep):
            return f"{run['html_url']} was replaced by a newer run."
        if requeues == MAX_REQUEUES:
            return (f"GitHub had no free runner for {run['html_url']} after {requeues + 1} attempts. "
                    'Nothing in this change failed; re-run this job when runners are available.')
        if retrying(lambda: older_edge_checks_unfinished(github, run), sleep):
            if held is None:
                held = clock()
                print(f"Holding {run['html_url']} until the app checks of older edge commits finish.", flush=True)
            sleep(HOLD_POLL)
            continue
        if run['event'] == 'pull_request' and retrying(lambda: edge_waiting(github, run), sleep):
            if held is None:
                held = clock()
                print(f"Holding {run['html_url']} while an edge run has no runner, for at most {PULL_REQUEST_HOLDBACK // 60} minutes.", flush=True)
            if clock() - held < PULL_REQUEST_HOLDBACK:
                sleep(HOLD_POLL)
                continue
            print(f"Held {run['html_url']} for {PULL_REQUEST_HOLDBACK // 60} minutes; re-queueing it.", flush=True)
        requeues += 1
        print(f"No runner picked up {run['html_url']}; re-queueing ({requeues} of {MAX_REQUEUES}).", flush=True)
        try:
            github.requeue(run_id, lost)
            attempt = run['run_attempt']
        except (OSError, subprocess.TimeoutExpired) as error:
            print(f'GitHub API: {error}', flush=True)
            sleep(30)
    return f'Run {run_id} was still waiting for a runner or running when this job ran out of time.'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo')
    parser.add_argument('--run-id', type=int)
    parser.add_argument('--workflow')
    parser.add_argument('--event')
    parser.add_argument('--branch')
    parser.add_argument('--sha')
    parser.add_argument('--end-replaced', action='store_true')
    parser.add_argument('--main-run-needed', action='store_true')
    parser.add_argument('--accept-result', action='store_true')
    parser.add_argument('--konan-cache-hash', action='store_true')
    parser.add_argument('--root', default='.')
    parser.add_argument('--out')
    parser.add_argument('--minutes', type=int, default=330)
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
    run_id = args.run_id or accept_or_find(github, args.workflow, args.event, args.branch, args.sha,
                                           time.sleep, args.accept_result)
    if run_id is None:
        print(f'Accepted the successful {args.workflow} run for {args.sha}.', flush=True)
        return
    print(f'Following https://github.com/{args.repo}/actions/runs/{run_id}', flush=True)
    problem = follow(github, run_id, time.monotonic() + args.minutes * 60)
    if problem:
        print(f'::error::{problem}')
        sys.exit(1)


if __name__ == '__main__':
    main()
