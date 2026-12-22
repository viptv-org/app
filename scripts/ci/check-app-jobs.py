import json
import os


def expected(event):
    return {
        'compile-android': 'skipped' if event == 'pull_request' else 'success',
        'submodule-guard': 'success' if event == 'pull_request' else 'skipped',
        **dict.fromkeys(('compile-wasm', 'compile-ios', 'compile-android-app', 'android-host-test', 'ios-simulator', 'linux-mpv-runtime', 'native-prep', 'desktop-test', 'baseline-profile'), 'success'),
    }


def validate(jobs, event):
    required = expected(event)
    return set(jobs) == set(required) and all(jobs[name].get('result') == result for name, result in required.items())


if __name__ == '__main__':
    jobs = json.loads(os.environ['JOB_RESULTS'])
    print(json.dumps(jobs, indent=2))
    if not validate(jobs, os.environ['GITHUB_EVENT_NAME']):
        raise SystemExit('Every required app check must succeed; only event-specific jobs may skip.')