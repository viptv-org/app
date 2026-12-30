"""Fail when a packaged desktop or web build does not carry the version of the commit it was built from."""
import argparse
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
NATIVE_INSTALLERS = {
    'deb': ('linux-amd64', 'linux-x64-deb', '.deb'),
    'archive': ('linux-amd64', 'linux-x64', '.tar.gz'),
    'msi': ('windows-x64', 'windows-x64', '.msi'),
}


def native_installer_name(kind, version):
    platform, _, suffix = NATIVE_INSTALLERS[kind]
    return f'viptv-desktop-native-{platform}-{version}{suffix}'


def commit(root, ref='HEAD'):
    def git(*arguments):
        return subprocess.check_output(['git', *arguments], cwd=root, text=True).strip()
    if git('rev-parse', '--is-shallow-repository') != 'false':
        raise ValueError('The checkout is shallow, so its commit count is not the version: set fetch-depth: 0 on actions/checkout')
    return int(git('rev-list', '--count', ref)), git('rev-parse', '--short=7', f'{ref}^{{commit}}')


def only(paths, what):
    found = sorted(paths)
    if len(found) != 1:
        raise ValueError(f'Expected one {what}, found {len(found)}: {", ".join(map(str, found))}')
    return found[0]


def desktop_fields(build, count, sha):
    config = only(build.glob('VIPTV.cfg'), f'native build config under {build}')
    options = dict(re.findall(r'^java-options=-D(viptv\.version\.\w+)=(.*?)\s*$', config.read_text(encoding='utf-8'), re.M))
    yield 'viptv.version.code', options.get('viptv.version.code'), str(1000 + count)
    yield 'viptv.version.name', options.get('viptv.version.name'), f'0.1.{count}+{sha}'
    files = sorted(p.name for p in build.iterdir() if p != config)
    kinds = ("msi",) if any(name.endswith(".msi") for name in files) else ("deb", "archive")
    expected = sorted(native_installer_name(kind, f'0.1.{count}+{sha}') for kind in kinds)
    yield 'installers', files, expected


def web_fields(build, count, sha):
    found = re.search(r'<meta name="viptv-version" content="([^"]*)">', (build / 'index.html').read_text(encoding='utf-8'))
    yield 'viptv-version', found and found.group(1), f'0.1.{count}+{sha}'


def check(build, root=ROOT):
    fields = web_fields if (build / 'index.html').is_file() else desktop_fields
    checked = list(fields(build, *commit(root)))
    wrong = [f'{field} is {packaged}, expected {expected}' for field, packaged, expected in checked if packaged != expected]
    if wrong:
        raise ValueError('The packaged version is not the version of its commit: ' + '; '.join(wrong))
    return checked


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path, help='desktop-release, or the web distribution')
    try:
        for field, packaged, _ in check(parser.parse_args().build):
            print(f'{field} = {packaged}')
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))


if __name__ == '__main__':
    main()
