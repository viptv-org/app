import json
import os


def expected(event, ref='refs/heads/edge'):
    return {
        'decide': 'success' if event == 'push' and ref == 'refs/heads/main' else 'skipped',
        'compile-android': 'skipped' if event == 'pull_request' else 'success',
        'submodule-guard': 'success' if event == 'pull_request' else 'skipped',
        **dict.fromkeys(('compile-wasm', 'compile-ios', 'compile-android-app', 'android-host-test', 'ios-simulator', 'linux-mpv-runtime', 'native-prep', 'licences', 'desktop-test', 'baseline-profile'), 'success'),
    }


def validate(jobs, event, ref='refs/heads/edge'):
    required = expected(event, ref)
    return set(jobs) == set(required) and all(jobs[name].get('result') == result for name, result in required.items())


if __name__ == '__main__':
    jobs = json.loads(os.environ['JOB_RESULTS'])
    print(json.dumps(jobs, indent=2))
    if not validate(jobs, os.environ['GITHUB_EVENT_NAME'], os.environ.get('GITHUB_REF', '')):
        raise SystemExit('Every required app check must succeed; only event-specific jobs may skip.')
