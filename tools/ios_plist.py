#!/usr/bin/env python3
"""The built iOS app's Info.plist.

`write` merges iosApp/Info.plist with the QA keys and the git version that
:composeApp:writeBuildVersion records, so the bundle names the build it was made
from. `check` asserts the keys the app needs on a built bundle and proves it
fails on each missing one.
"""
import argparse
import copy
import plistlib
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'iosApp/Info.plist'
QA = ROOT / 'iosApp/Info-QA.plist'
VERSION_FILE = ROOT / 'composeApp/build/version/build-version.properties'
ORIENTATIONS = ['UIInterfaceOrientationPortrait', 'UIInterfaceOrientationPortraitUpsideDown',
                'UIInterfaceOrientationLandscapeLeft', 'UIInterfaceOrientationLandscapeRight']
APPLE_VERSION = re.compile(r'\A\d+(\.\d+){0,2}\Z')


def load(path):
    with open(path, 'rb') as handle:
        return plistlib.load(handle)


def dump(plist, path):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    with open(path, 'wb') as handle:
        plistlib.dump(plist, handle, sort_keys=True)


def read_version(path):
    values = dict(line.split('=', 1) for line in Path(path).read_text().splitlines() if '=' in line)
    name, code = values.get('name'), values.get('code')
    if name is None or code is None:
        raise SystemExit(f'{path}: no name= and code=; run :composeApp:writeBuildVersion first')
    short = name.split('+')[0]
    if not APPLE_VERSION.match(short) or not APPLE_VERSION.match(code):
        raise SystemExit(f'{path}: {name} is not an Apple version (three integers at most)')
    return short, code


def write(args):
    plist = load(args.base)
    if args.qa:
        plist.update(load(QA))
    short, build = read_version(args.version_file)
    plist['CFBundleShortVersionString'] = short
    plist['CFBundleVersion'] = build
    dump(plist, args.out)
    print(f'{args.out}: {plist["CFBundleDisplayName"]} {short} ({build})')


MISSING = object()


def dig(plist, path):
    value = plist
    for key in path:
        if not isinstance(value, dict) or key not in value:
            return MISSING
        value = value[key]
    return value


def problems(plist, short, build, qa):
    def expect(path, wanted):
        value = dig(plist, path)
        if value is MISSING:
            return [f'missing {".".join(path)}']
        if value != wanted:
            return [f'{".".join(path)} is {value!r}, not {wanted!r}']
        return []

    found = []
    found += expect(('CFBundleShortVersionString',), short)
    found += expect(('CFBundleVersion',), build)
    found += expect(('CFBundleIdentifier',), 'org.viptv.iosapp')
    found += expect(('CFBundleExecutable',), 'VIPTVApp')
    found += expect(('CFBundleDisplayName',), 'VIPTV')
    found += expect(('CFBundlePackageType',), 'APPL')
    found += expect(('MinimumOSVersion',), '16.0')
    found += expect(('UIDeviceFamily',), [1, 2])
    found += expect(('CADisableMinimumFrameDurationOnPhone',), True)
    found += expect(('UIUserInterfaceStyle',), 'Dark')
    found += expect(('UIBackgroundModes',), ['audio'])
    found += expect(('UIViewControllerBasedStatusBarAppearance',), True)
    found += expect(('UILaunchScreen', 'UIColorName'), 'LaunchBackground')
    found += expect(('NSAccentColorName',), 'AccentColor')
    found += expect(('CFBundleIcons', 'CFBundlePrimaryIcon', 'CFBundleIconName'), 'AppIcon')
    found += expect(('CFBundleIcons~ipad', 'CFBundlePrimaryIcon', 'CFBundleIconName'), 'AppIcon')
    found += expect(('UISupportedInterfaceOrientations',),
                    ['UIInterfaceOrientationPortrait', 'UIInterfaceOrientationLandscapeLeft',
                     'UIInterfaceOrientationLandscapeRight'])
    found += expect(('UISupportedInterfaceOrientations~ipad',), ORIENTATIONS)
    for name in ('CFBundleShortVersionString', 'CFBundleVersion'):
        value = plist.get(name)
        if not isinstance(value, str) or not APPLE_VERSION.match(value):
            found.append(f'{name} is {value!r}, not one to three dot-separated integers')
    if not plist.get('UILaunchScreen'):
        found.append('UILaunchScreen is empty, so iOS pads the app on a legacy canvas')
    ats = plist.get('NSAppTransportSecurity')
    if qa and not (ats or {}).get('NSExceptionDomains', {}).get('viptv.local.test'):
        found.append('a QA build needs the viptv.local.test ATS exception')
    if not qa and ats is not None:
        found.append('a release build keeps default ATS, so NSAppTransportSecurity must be absent')
    return found


REQUIRED = [('CFBundleShortVersionString',), ('CFBundleVersion',), ('CFBundleIdentifier',),
            ('CFBundleExecutable',), ('CFBundleDisplayName',), ('CFBundlePackageType',),
            ('MinimumOSVersion',), ('NSAccentColorName',), ('UIDeviceFamily',), ('CADisableMinimumFrameDurationOnPhone',),
            ('UIUserInterfaceStyle',), ('UIBackgroundModes',), ('UIViewControllerBasedStatusBarAppearance',), ('UILaunchScreen', 'UIColorName'), ('CFBundleIcons',),
            ('CFBundleIcons~ipad',), ('UISupportedInterfaceOrientations',),
            ('UISupportedInterfaceOrientations~ipad',)]


def without(plist, path):
    pruned = copy.deepcopy(plist)
    parent = pruned
    for key in path[:-1]:
        parent = parent[key]
    del parent[path[-1]]
    return pruned


def self_test(plist, short, build, qa):
    if problems(plist, short, build, qa):
        raise SystemExit('the plist already fails: a missing key cannot be told from a wrong value')
    if qa:
        proofs = [path for path in REQUIRED] + [('NSAppTransportSecurity',)]
    else:
        proofs = [path for path in REQUIRED]
    for path in proofs:
        if not problems(without(plist, path), short, build, qa):
            raise SystemExit(f'removing {".".join(path)} still passes')
    if not qa:
        with_ats = copy.deepcopy(plist)
        with_ats['NSAppTransportSecurity'] = {'NSExceptionDomains': {'viptv.local.test': {}}}
        if not problems(with_ats, short, build, qa):
            raise SystemExit('a release build with the QA ATS exception still passes')
    print(f'self-test: each of {len(proofs)} required keys fails the check when missing')


def check(args):
    short, build = read_version(args.version_file)
    plist = load(args.plist)
    print(f'checking {args.plist}: {short} ({build})' + (', QA' if args.qa else ''))
    if args.self_test:
        self_test(plist, short, build, args.qa)
    bundle = Path(args.plist).parent
    found = problems(plist, short, build, args.qa)
    if bundle.name.endswith('.app'):
        for name in ('Assets.car', 'VIPTVApp'):
            if not (bundle / name).exists():
                found.append(f'the bundle has no {name}')
    if found:
        for line in found:
            print(f'FAIL {line}', file=sys.stderr)
        raise SystemExit(1)
    print('the built bundle declares the launch screen, icon, version, orientations and appearance')


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest='command', required=True)
    write_command = commands.add_parser('write')
    write_command.add_argument('--base', type=Path, default=BASE)
    write_command.add_argument('--qa', action='store_true')
    write_command.add_argument('--version-file', type=Path, default=VERSION_FILE)
    write_command.add_argument('--out', type=Path, required=True)
    write_command.set_defaults(run=write)
    check_command = commands.add_parser('check')
    check_command.add_argument('plist', type=Path)
    check_command.add_argument('--version-file', type=Path, default=VERSION_FILE)
    check_command.add_argument('--qa', action='store_true')
    check_command.add_argument('--self-test', action='store_true')
    check_command.set_defaults(run=check)
    args = parser.parse_args()
    args.run(args)


if __name__ == '__main__':
    main()
