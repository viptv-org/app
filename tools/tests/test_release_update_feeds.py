import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SPEC = importlib.util.spec_from_file_location('release_update_feeds', Path(__file__).parents[1] / 'release_update_feeds.py')
feeds = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(feeds)

BASE = 'https://releases.example/download/prerelease-2'
UNIVERSAL = ('armeabi-v7a', 'arm64-v8a', 'x86_64')


class ReleaseUpdateFeedsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repository, self.assets, self.out, self.current = (self.root / name for name in ('repo', 'assets', 'out', 'current'))
        for directory in (self.repository, self.assets, self.current):
            directory.mkdir()
        self.git('init', '-q')
        for number in range(3):
            self.git('-c', 'user.name=t', '-c', 'user.email=t@example.com', 'commit', '-q', '--allow-empty', '-m', str(number))
            self.git('-c', 'user.name=t', '-c', 'user.email=t@example.com', 'tag', '-a', f'prerelease-{number + 1}', '-m', 'release')
        self.name = f'0.1.2+{self.git("rev-parse", "--short=7", "prerelease-2^{commit}")}'
        self.checked = []
        signer = patch.object(feeds, 'verify_apk', self.verify_apk)
        signer.start()
        self.addCleanup(signer.stop)

    def git(self, *arguments):
        return subprocess.check_output(['git', *arguments], cwd=self.repository, text=True).strip()

    def verify_apk(self, apk, ref):
        self.checked.append((apk.name, ref))
        if b'other key' in apk.read_bytes():
            raise ValueError('APK signing certificate does not match the pinned release identity')

    def apk(self, kind, abis, comment=b''):
        path = self.assets / f'viptv-android-{kind}-{self.name}.apk'
        with zipfile.ZipFile(path, 'w') as archive:
            for abi in abis:
                for library in ('libviptv_core.so', 'libffmpegJNI.so'):
                    archive.writestr(f'lib/{abi}/{library}', kind)
            archive.comment = comment
        return path

    def installer(self, system, suffix, name=None):
        path = self.assets / f'viptv-desktop-{system}-{name or self.name}{suffix}'
        path.write_bytes(system.encode())
        return path

    def deb(self, code=1002, name=None):
        package = self.root / 'package'
        (package / 'DEBIAN').mkdir(parents=True)
        (package / 'DEBIAN/control').write_text('Package: viptv\nVersion: 1\nArchitecture: amd64\nMaintainer: t <t@example.com>\nDescription: t\n')
        (package / 'opt/viptv/lib/app').mkdir(parents=True)
        (package / 'opt/viptv/lib/app/VIPTV.cfg').write_text(f'java-options=-Dviptv.version.code={code}\njava-options=-Dviptv.version.name={name or self.name}\n')
        path = self.assets / f'viptv-desktop-native-linux-amd64-{self.name}.deb'
        subprocess.run(['dpkg-deb', '--build', '--root-owner-group', str(package), str(path)], check=True, capture_output=True)
        return path

    def write(self):
        return feeds.write_feeds(self.assets, self.out, BASE, 'prerelease-2', self.current, self.repository)

    def feed(self, name):
        return json.loads((self.out / f'update-{name}.json').read_text())

    def assertNames(self, entry, asset):
        self.assertEqual(f'{BASE}/{asset.name.replace("+", "%2B")}', entry['url'])
        self.assertEqual(hashlib.sha256(asset.read_bytes()).hexdigest(), entry['sha256'])
        self.assertEqual(asset.stat().st_size, entry['size'])

    def test_only_new_native_installers_advance_the_existing_desktop_feeds(self):
        self.installer('windows-x64', '.msi')
        self.installer('macos-arm64', '.dmg')
        self.installer('linux-amd64', '.deb')
        self.assertEqual([], self.write())
        msi = self.installer('native-windows-x64', '.msi')
        self.assertEqual(['update-windows-x64.json'], self.write())
        self.assertNames(self.feed('windows-x64'), msi)

    def test_archive_and_deb_keep_separate_linux_update_channels(self):
        image = self.root / 'VIPTV'
        (image / 'bin').mkdir(parents=True)
        (image / 'lib/app').mkdir(parents=True)
        launcher = image / 'bin/VIPTV'
        launcher.write_text('#!/bin/sh\n')
        launcher.chmod(0o755)
        (image / 'lib/app/VIPTV.cfg').write_text(f'java-options=-Dviptv.version.code=1002\njava-options=-Dviptv.version.name={self.name}\n')
        archive = self.installer('native-linux-amd64', '.tar.gz')
        from publish_desktop_update import pack_image
        pack_image(str(image), str(archive))
        self.write()
        self.assertNames(self.feed('linux-x64'), archive)
        self.assertEqual('archive', self.feed('linux-x64')['kind'])
        self.assertFalse((self.out / 'update-linux-x64-deb.json').exists())

    def test_every_build_of_a_release_gets_a_feed_that_names_its_own_asset(self):
        apk = self.apk('universal', UNIVERSAL)
        msi = self.installer('native-windows-x64', '.msi')
        (self.assets / 'SHA256SUMS.txt').write_text('sums')
        self.assertEqual(['update-android.json', 'update-windows-x64.json'], self.write())
        for name, asset, kind in (('android', apk, None), ('windows-x64', msi, 'msi')):
            feed = self.feed(name)
            self.assertEqual((1002, self.name, kind), (feed['version_code'], feed['version_name'], feed.get('kind')))
            self.assertNames(feed, asset)
        self.assertNotIn('apks', self.feed('android'))
        self.assertEqual([(apk.name, 'prerelease-2')], self.checked)

    @unittest.skipUnless(shutil.which('dpkg-deb'), 'needs dpkg-deb')
    def test_a_deb_is_read_for_its_version(self):
        deb = self.deb()
        self.write()
        self.assertNames(self.feed('linux-x64-deb'), deb)
        self.assertEqual('deb', self.feed('linux-x64-deb')['kind'])
        for code, message in (('1001', 'is version'), ('', 'carries no version')):
            shutil.rmtree(self.root / 'package')
            self.deb(code)
            with self.subTest(message), self.assertRaisesRegex(ValueError, message):
                self.write()

    def test_single_abi_apks_are_listed_next_to_the_universal_one(self):
        universal = self.apk('universal', UNIVERSAL)
        splits = {abi: self.apk(abi, [abi]) for abi in UNIVERSAL}
        self.write()
        feed = self.feed('android')
        self.assertNames(feed, universal)
        self.assertEqual(set(UNIVERSAL), set(feed['apks']))
        for abi, asset in splits.items():
            self.assertNames(feed['apks'][abi], asset)

    def test_a_build_that_does_not_belong_to_the_release_stops_before_any_feed_is_written(self):
        cases = {
            'pinned release': lambda: self.apk('universal', UNIVERSAL, b'other key'),
            'no universal': lambda: self.apk('arm64-v8a', ['arm64-v8a']),
            'packages ABIs': lambda: self.apk('pair', ['arm64-v8a', 'x86_64']),
            "doesn't carry": lambda: self.installer('native-windows-x64', '.msi', '0.1.1+abcdef0'),
            "doesn't name its system": lambda: self.installer('native-windows-arm64', '.msi'),
        }
        for message, add in cases.items():
            with self.subTest(message):
                added = add()
                with self.assertRaisesRegex(ValueError, message):
                    self.write()
                self.assertFalse(self.out.exists())
                added.unlink()

    def test_two_builds_for_one_system_are_refused(self):
        installer = self.installer('native-windows-x64', '.msi')
        with self.assertRaisesRegex(ValueError, 'Two installers for windows-x64'):
            feeds.desktop_feeds([installer, installer], {'version_name': self.name}, BASE)

    def test_an_older_release_never_replaces_a_newer_feed(self):
        self.apk('universal', UNIVERSAL)
        self.installer('native-windows-x64', '.msi')
        (self.current / 'update-android.json').write_text(json.dumps({'version_code': 1003}))
        (self.current / 'update-windows-x64.json').write_text(json.dumps({'version_code': 1002}))
        self.assertEqual(['update-windows-x64.json'], self.write())
        self.assertFalse((self.out / 'update-android.json').exists())

    def test_a_release_without_an_app_writes_nothing(self):
        (self.assets / 'viptv-webos.ipk').write_bytes(b'tv')
        self.assertEqual([], self.write())


if __name__ == '__main__':
    unittest.main()
