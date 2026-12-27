"""Find the Linux mpv runtime that app checks built from this checkout's recipe.

app checks names the artifact after the recipe. A push that changes the recipe starts its app checks at the same time,
so this waits for the artifact, and fails when none turns up.
"""
import argparse
import importlib.util
import json
from pathlib import Path
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
SHARED_BRANCHES = ('edge', 'main')
WAIT = 20 * 60
POLL = 20

spec = importlib.util.spec_from_file_location('build_linux_mpv_runtime', ROOT / 'tools/build_linux_mpv_runtime.py')
recipe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(recipe)


def artifacts(repo, name):
    result = subprocess.run(['gh', 'api', f'repos/{repo}/actions/artifacts?name={name}&per_page=100'],
                            capture_output=True, text=True, timeout=60)
    if result.returncode:
        raise OSError(result.stderr.strip())
    return json.loads(result.stdout)['artifacts']


def newest_run(found, branches):
    usable = [artifact for artifact in found if not artifact['expired']
              and artifact['workflow_run']['head_repository_id'] == artifact['workflow_run']['repository_id']
              and artifact['workflow_run']['head_branch'] in branches]
    return max(usable, key=lambda artifact: artifact['created_at'])['workflow_run']['id'] if usable else None


def wait_for_run(find, branches, wait=WAIT, clock=time.monotonic, sleep=time.sleep):
    deadline = clock() + wait
    while True:
        try:
            run = newest_run(find(), branches)
            problem = 'app checks has no such artifact'
        except (OSError, subprocess.TimeoutExpired, ValueError) as error:
            run, problem = None, f'cannot list the artifacts: {error}'
        if run is not None:
            return run
        if clock() >= deadline:
            raise SystemExit(f'The mpv runtime the app ships is missing: {problem}.')
        print(f'Waiting for the mpv runtime: {problem}.', flush=True)
        sleep(POLL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', required=True)
    parser.add_argument('--branch', required=True)
    parser.add_argument('--out', required=True)
    args = parser.parse_args()
    name = recipe.cache_key()
    run = wait_for_run(lambda: artifacts(args.repo, name), {*SHARED_BRANCHES, args.branch})
    print(f'Testing against {name} from run {run}.')
    with open(args.out, 'a') as handle:
        handle.write(f'name={name}\nrun={run}\n')


if __name__ == '__main__':
    main()
