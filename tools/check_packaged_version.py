"""Fail when a packaged desktop or web build does not carry the version of the commit it was built from."""
import argparse
from pathlib import Path
import plistlib
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
INSTALLERS = {'.deb': 'viptv-experiment_0.1.{}_amd64.deb', '.msi': 'VIPTV-0.1.{}.msi', '.dmg': 'VIPTV-1.0.{}.dmg'}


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
    """(field, packaged value, value of the commit) for the app and the installer under compose/binaries/main."""
    config = only((build / 'app').rglob('VIPTV.cfg'), f'launcher config under {build / "app"}')
    options = dict(re.findall(r'^java-options=-D(viptv\.version\.\w+)=(.*?)\s*$', config.read_text(encoding='utf-8'), re.M))
    yield 'viptv.version.code', options.get('viptv.version.code'), str(1000 + count)
    yield 'viptv.version.name', options.get('viptv.version.name'), f'0.1.{count}+{sha}'
    for bundle in (build / 'app').glob('*.app'):
        info = plistlib.loads((bundle / 'Contents/Info.plist').read_bytes())
        for key in ('CFBundleVersion', 'CFBundleShortVersionString'):
            yield key, info.get(key), f'1.0.{count}'
    installer = only((path for path in build.glob('*/*') if path.suffix in INSTALLERS), f'installer under {build}')
    yield 'installer', installer.name, INSTALLERS[installer.suffix].format(count)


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
    parser.add_argument('build', type=Path, help='compose/binaries/main, or the web distribution')
    try:
        for field, packaged, _ in check(parser.parse_args().build):
            print(f'{field} = {packaged}')
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))


if __name__ == '__main__':
    main()
