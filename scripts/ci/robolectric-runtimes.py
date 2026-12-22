"""Fetch the Android runtimes Robolectric downloads from Maven Central.

Robolectric resolves one android-all-instrumented jar per API level the host
tests ask for, and it does that inside the test JVM, so a refused download fails
test classes. This script downloads them before the tests start, with retries,
and never runs a test itself. Which jars exist for which API level comes from
Robolectric's own SDK table, so a Robolectric upgrade needs no change here.
"""

import argparse
import os
from pathlib import Path
import re
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
HOST_TESTS = Path('composeApp/src/androidHostTest')
BUILD_SCRIPT = Path('composeApp/build.gradle.kts')
CLASSPATH = Path('composeApp/build/robolectric-classpath.txt')
WRITE_CLASSPATH = ':composeApp:writeAndroidHostTestRuntimeClasspath'
RESOLVER = Path('scripts/ci/RobolectricRuntimes.java')

CONFIG = re.compile(r'@Config\(([^)]*)\)')
SDK = re.compile(r'sdk\s*=\s*(\[[^\]]*\]|[0-9]+)')
COMPILE_SDK = re.compile(r'compileSdk\s*=\s*([0-9]+)')
DIGITS = re.compile(r'[0-9]+')


def levels(root=ROOT):
    wanted = set()
    for path in sorted((Path(root) / HOST_TESTS).rglob('*.kt')):
        for config in CONFIG.findall(path.read_text()):
            for value in SDK.findall(config):
                wanted.update(int(level) for level in DIGITS.findall(value))
    compile_sdk = COMPILE_SDK.search((Path(root) / BUILD_SCRIPT).read_text())
    if compile_sdk is None:
        raise SystemExit(f'{BUILD_SCRIPT} declares no compileSdk')
    return sorted(wanted | {int(compile_sdk.group(1))})


def classpath(root=ROOT, run=subprocess.run):
    target = Path(root) / CLASSPATH
    if not target.exists():
        run([str(Path(root) / 'gradlew'), '-q', '--max-workers=1', WRITE_CLASSPATH], cwd=root, check=True)
    return os.pathsep.join(target.read_text().split())


def java():
    home = os.environ.get('JAVA_HOME')
    return str(Path(home) / 'bin/java') if home else 'java'


def say(text):
    print(text, flush=True)


def fetch(attempts=3, backoff=20, timeout=600, root=ROOT, run=subprocess.run,
          sleep=time.sleep, log=say):
    wanted = levels(root)
    for attempt in range(1, attempts + 1):
        log(f'attempt {attempt} of {attempts}: Android runtimes for API '
            f'{", ".join(str(level) for level in wanted)}')
        command = [java(), '-cp', classpath(root, run), str(Path(root) / RESOLVER),
                   *[str(level) for level in wanted]]
        try:
            status = run(command, cwd=root, timeout=timeout).returncode
        except subprocess.TimeoutExpired:
            status = f'timed out after {timeout}s'
        if status == 0:
            return 0
        if attempt < attempts:
            delay = backoff * attempt
            log(f'attempt {attempt} failed ({status}); retrying in {delay}s')
            sleep(delay)
    return 1


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('levels', help='print the API levels the host tests use')
    fetch_parser = commands.add_parser('fetch', help='download the runtimes these tests need')
    fetch_parser.add_argument('--attempts', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_ATTEMPTS', 3)))
    fetch_parser.add_argument('--backoff', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_BACKOFF', 20)))
    fetch_parser.add_argument('--timeout', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_TIMEOUT', 600)))
    args = parser.parse_args(argv)
    if args.command == 'levels':
        print(' '.join(str(level) for level in levels()))
        return 0
    return fetch(attempts=args.attempts, backoff=args.backoff, timeout=args.timeout)


if __name__ == '__main__':
    raise SystemExit(main())