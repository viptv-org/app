"""Fetch the Android runtimes Robolectric downloads from Maven Central.

Robolectric resolves one android-all-instrumented jar per API level the host
tests ask for, and it does that inside the test JVM, so a refused download fails
test classes. This script downloads them before the tests start, retrying from a
mirror when Maven Central refuses, and never runs a test itself. Which jars exist for which API level comes from
Robolectric's own SDK table, so a Robolectric upgrade needs no change here.
"""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
HOST_TESTS = Path('composeApp/src/androidHostTest')
BUILD_SCRIPT = Path('composeApp/build.gradle.kts')
CLASSPATH = Path('composeApp/build/robolectric-classpath.txt')
RUNTIME_LIST = Path('composeApp/build/robolectric-runtimes.txt')
WRITE_CLASSPATH = ':composeApp:writeAndroidHostTestRuntimeClasspath'
RESOLVER = Path('scripts/ci/RobolectricRuntimes.java')
KEY_PREFIX = 'robolectric-runtimes-v2'
REPOSITORIES = (
    'https://repo1.maven.org/maven2',
    'https://maven-central.storage-download.googleapis.com/maven2',
)

CONFIG = re.compile(r'@Config\(([^)]*)\)')
SDK = re.compile(r'sdk\s*=\s*(\[[^\]]*\]|[^,)]+)')
LEVEL = re.compile(r'^[0-9]+$')
VERSION_ENTRY = re.compile(r'org\.robolectric:robolectric:([^"\'\s)]+)')
PLAIN_VERSION = re.compile(r'^[0-9][0-9A-Za-z.+-]*$')


def parse_levels(source, name):
    wanted = set()
    for config in CONFIG.findall(source):
        for value in SDK.findall(config):
            entries = value.strip()
            if entries.startswith('[') and entries.endswith(']'):
                entries = entries[1:-1]
            for entry in entries.split(','):
                entry = entry.strip()
                if not LEVEL.match(entry):
                    raise SystemExit(
                        f'{name}: @Config(sdk = ...) needs plain API level numbers, found {entry!r}')
                wanted.add(int(entry))
    return wanted


def levels(root=ROOT):
    wanted = set()
    for path in sorted((Path(root) / HOST_TESTS).rglob('*.kt')):
        wanted |= parse_levels(path.read_text(), path.relative_to(root))
    compile_sdk = re.search(r'compileSdk\s*=\s*([0-9]+)', (Path(root) / BUILD_SCRIPT).read_text())
    if compile_sdk is None:
        raise SystemExit(f'{BUILD_SCRIPT} declares no compileSdk')
    return sorted(wanted | {int(compile_sdk.group(1))})


def robolectric_version(root=ROOT):
    versions = sorted(set(VERSION_ENTRY.findall((Path(root) / BUILD_SCRIPT).read_text())))
    if not versions:
        raise SystemExit(f'{BUILD_SCRIPT} declares no org.robolectric:robolectric:<version> dependency')
    if len(versions) > 1:
        raise SystemExit(f'{BUILD_SCRIPT} declares several Robolectric versions: {", ".join(versions)}')
    if not PLAIN_VERSION.match(versions[0]):
        raise SystemExit(f'{BUILD_SCRIPT}: Robolectric version {versions[0]!r} is not a plain version')
    return versions[0]


def cache_key(system, root=ROOT):
    if not system:
        raise SystemExit('the cache key needs the runner OS')
    level_text = '.'.join(str(level) for level in levels(root))
    return f'{KEY_PREFIX}-{system}-{robolectric_version(root)}-{level_text}'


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


def prune(jars, log=say):
    kept = {Path(jar).parent for jar in jars if jar}
    if not kept:
        raise SystemExit('Robolectric resolved no runtimes')
    groups = sorted({directory.parents[1] for directory in kept})
    if len(groups) > 1:
        raise SystemExit(f'Robolectric runtimes span several repositories: {groups}')
    for path in sorted(groups[0].rglob('*'), key=lambda item: len(item.parts), reverse=True):
        if path.is_dir() and path not in kept and not any(directory.is_relative_to(path) for directory in kept):
            shutil.rmtree(path, ignore_errors=True)
            log(f'removed unused runtime {path}')


def fetch(attempts=3, backoff=20, timeout=600, root=ROOT, run=subprocess.run,
          sleep=time.sleep, log=say, keep_only_wanted=False):
    wanted = levels(root)
    resolved = Path(root) / RUNTIME_LIST
    for attempt in range(1, attempts + 1):
        repository = REPOSITORIES[(attempt - 1) % len(REPOSITORIES)]
        log(f'attempt {attempt} of {attempts}: Android runtimes for API '
            f'{", ".join(str(level) for level in wanted)} from {repository}')
        command = [java(), '-cp', classpath(root, run), f'-Drobolectric.dependency.repo.url={repository}',
                   str(Path(root) / RESOLVER), str(resolved),
                   *[str(level) for level in wanted]]
        try:
            status = run(command, cwd=root, timeout=timeout).returncode
        except subprocess.TimeoutExpired:
            status = f'timed out after {timeout}s'
        if status == 0:
            if keep_only_wanted:
                prune(resolved.read_text().split(), log=log)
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
    key_parser = commands.add_parser('key', help='print the runtime cache key, without running Gradle')
    key_parser.add_argument('--os', required=True, help='the runner OS, as in runner.os')
    fetch_parser = commands.add_parser('fetch', help='download the runtimes these tests need')
    fetch_parser.add_argument('--attempts', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_ATTEMPTS', 3)))
    fetch_parser.add_argument('--backoff', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_BACKOFF', 20)))
    fetch_parser.add_argument('--timeout', type=int,
                              default=int(os.environ.get('ROBOLECTRIC_FETCH_TIMEOUT', 600)))
    fetch_parser.add_argument('--prune', action='store_true',
                              help='delete every other Robolectric artifact from the Maven repository')
    args = parser.parse_args(argv)
    if args.command == 'levels':
        print(' '.join(str(level) for level in levels()))
        return 0
    if args.command == 'key':
        print(cache_key(args.os))
        return 0
    return fetch(attempts=args.attempts, backoff=args.backoff, timeout=args.timeout,
                 keep_only_wanted=args.prune)


if __name__ == '__main__':
    raise SystemExit(main())
