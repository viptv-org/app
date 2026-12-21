"""Follow a workflow run to its result, re-queueing jobs that GitHub never gave a runner, or end the runs it replaced."""
import argparse
import json
import subprocess
import sys
import time

MAX_REQUEUES = 5
NOT_ACQUIRED = 'was not acquired by Runner'
EVICTED = 'higher priority waiting request'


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
    found = github.runs(run['path'].split('@')[0].rsplit('/', 1)[-1], run['event'], run['head_branch'])
    return [other for other in found if other['head_sha'] != run['head_sha']
            and (other['head_repository'] or {}).get('id') == (run['head_repository'] or {}).get('id')]


def superseded(github, run):
    return any(other['id'] > run['id'] for other in siblings(github, run))


def end_replaced(github, run_id):
    try:
        for other in siblings(github, github.run(run_id)):
            if other['id'] < run_id and other['status'] != 'completed':
                print(f"Ending replaced run {other['html_url']}", flush=True)
                github.force_cancel(other['id'])
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f'::warning::Replaced runs may still hold a runner: {error}', flush=True)


def follow(github, run_id, deadline, sleep=time.sleep, clock=time.monotonic):
    """Return None when the run succeeds, otherwise why it did not."""
    requeues, attempt = 0, 0
    while clock() < deadline:
        run = retrying(lambda: github.run(run_id), sleep)
        if run['status'] != 'completed' or run['run_attempt'] <= attempt:
            sleep(30)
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
    parser.add_argument('--repo', required=True)
    parser.add_argument('--run-id', type=int)
    parser.add_argument('--workflow')
    parser.add_argument('--event')
    parser.add_argument('--branch')
    parser.add_argument('--sha')
    parser.add_argument('--end-replaced', action='store_true')
    parser.add_argument('--minutes', type=int, default=330)
    args = parser.parse_args()
    github = GitHub(args.repo)
    if args.end_replaced:
        return end_replaced(github, args.run_id)
    run_id = args.run_id or find(github, args.workflow, args.event, args.branch, args.sha, time.sleep)
    print(f'Following https://github.com/{args.repo}/actions/runs/{run_id}', flush=True)
    problem = follow(github, run_id, time.monotonic() + args.minutes * 60)
    if problem:
        print(f'::error::{problem}')
        sys.exit(1)


if __name__ == '__main__':
    main()
