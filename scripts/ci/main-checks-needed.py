"""Decide whether a push to main needs the full app checks.

A commit that already has successful app checks and iOS simulator runs from edge needs no runner here.
When the lookup fails the full checks run.
"""
import argparse
import json
import subprocess

APP_CHECKS = 'app-checks.yml'
IOS_SIMULATOR = 'ios-simulator.yml'
CHECKS_JOB = 'app checks'
SIMULATOR_JOB = 'iOS simulator app and tests'


class GitHub:
    def __init__(self, repo):
        self.repo = repo

    def call(self, path):
        result = subprocess.run(['gh', 'api', f'repos/{self.repo}/{path}'], capture_output=True, text=True, timeout=60)
        if result.returncode:
            raise OSError(result.stderr.strip())
        return json.loads(result.stdout or '{}')

    def commit_runs(self, workflow, sha):
        found = self.call(f'actions/workflows/{workflow}/runs?head_sha={sha}&per_page=100')['workflow_runs']
        return [run for run in found if run['head_sha'] == sha]

    def jobs(self, run_id):
        return self.call(f'actions/runs/{run_id}/jobs?filter=latest&per_page=100')['jobs']


def edge_success(github, workflow, sha, job_name):
    for run in github.commit_runs(workflow, sha):
        if run['event'] != 'push' or run['head_branch'] != 'edge' or run['conclusion'] != 'success':
            continue
        if any(job['name'] == job_name and job['conclusion'] == 'success' for job in github.jobs(run['id'])):
            return True
    return False


def decide(github, sha):
    try:
        if not edge_success(github, APP_CHECKS, sha, CHECKS_JOB):
            return True, 'no successful app checks run for this commit on edge'
        if not edge_success(github, IOS_SIMULATOR, sha, SIMULATOR_JOB):
            return True, 'no successful iOS simulator run for this commit on edge'
    except Exception as error:
        return True, f"cannot read the commit's edge runs: {error}"
    return False, 'app checks and iOS simulator already passed on edge'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', required=True)
    parser.add_argument('--sha', required=True)
    parser.add_argument('--out')
    args = parser.parse_args()
    needed, reason = decide(GitHub(args.repo), args.sha)
    print(f"main {'runs the full checks' if needed else 'uses the edge results'}: {reason}.", flush=True)
    line = f"run={'true' if needed else 'false'}\n"
    if args.out:
        with open(args.out, 'a') as handle:
            handle.write(line)
    else:
        print(line.strip())


if __name__ == '__main__':
    main()
