"""Decide whether a pull request needs the iOS simulator run on macOS.

Only a change that can behave differently on iOS than what Linux compiles and tests needs it.
HEAD is GitHub's merge of the pull request; its own changes start at the merge base of the two parents.
When those changes cannot be read the answer is that the run is needed.
"""
import argparse
import subprocess

FOLDERS = ('iosApp/', 'composeApp/src/ios', 'native/adapters/ios/', 'gradle/')
BUILD_SCRIPTS = '.gradle.kts'
FILES = (
    '.github/workflows/ios-simulator.yml',
    'composeApp/src/desktopMain/resources/viptv-app-icon.png',
    'gradle.properties',
    'gradlew',
    'scripts/ci/gradle-retry.sh',
    'scripts/ci/install-java-macos.sh',
    'scripts/ci/ios-run-needed.py',
    'scripts/ci/ios-shell-changed.sh',
    'scripts/ci/ios-simulator-screenshot.sh',
    'scripts/ci/macos-run.py',
    'tools/build_ios_app.sh',
    'tools/ios_plist.py',
)


def differs_on_ios(path):
    return path.startswith(FOLDERS) or path.endswith(BUILD_SCRIPTS) or path in FILES


def git(root, *args):
    return subprocess.run(['git', '-C', str(root), *args], check=True, capture_output=True, text=True, timeout=120).stdout


def changed_files(root, head, merge='HEAD'):
    parents = git(root, 'rev-list', '--parents', '-n', '1', merge).split()[1:]
    if len(parents) != 2 or parents[1] != head:
        raise ValueError(f'{merge} is not the merge of {head} into its base')
    base = git(root, 'merge-base', *parents).strip()
    files = [path for path in git(root, 'diff', '--name-only', '-z', '--no-renames', base, head).split('\0') if path]
    if not files:
        raise ValueError(f'{head} changes no file')
    return files


def decide(root, head, merge='HEAD'):
    """Whether the run is needed, and why."""
    try:
        files = changed_files(root, head, merge)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        detail = (getattr(error, 'stderr', None) or str(error)).strip()
        return True, f'cannot tell what this pull request changes: {detail}'
    found = [path for path in files if differs_on_ios(path)]
    if found:
        return True, f'this pull request changes {", ".join(found[:5])}' + (f' and {len(found) - 5} more' if len(found) > 5 else '')
    return False, f'the Linux checks cover everything this pull request changes (files: {len(files)})'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--head', required=True)
    parser.add_argument('--root', default='.')
    parser.add_argument('--out')
    args = parser.parse_args()
    needed, reason = decide(args.root, args.head)
    print(f"iOS simulator run {'needed' if needed else 'not needed'}: {reason}.", flush=True)
    if args.out:
        with open(args.out, 'a') as handle:
            handle.write(f"run={'true' if needed else 'false'}\n")


if __name__ == '__main__':
    main()
