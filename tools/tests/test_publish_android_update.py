import hashlib
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

TOOL = Path(__file__).parents[1] / 'publish_android_update.py'
REQUIRED = ('libviptv_core.so', 'libffmpegJNI.so')

class PublishAndroidUpdateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.feed = self.root / 'feed'
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        aapt2 = self.bin / 'aapt2'
        aapt2.write_text('#!/bin/sh\ncat "$3.badging"\n')
        aapt2.chmod(aapt2.stat().st_mode | stat.S_IXUSR)
        self.env = dict(os.environ, PATH=f'{self.bin}{os.pathsep}{os.environ["PATH"]}')
        self.env.pop('VIPTV_ANDROID_SPLIT_APKS', None)
        self.env.pop('ANDROID_HOME', None)
        self.env.pop('ANDROID_SDK_ROOT', None)

    def tearDown(self):
        self.temp.cleanup()

    def apk(self, name, abis, code=1312, version_name='0.1.1312+abc1234', package='org.viptv.experiment', libraries=REQUIRED, payload=b''):
        path = self.root / name
        with zipfile.ZipFile(path, 'w') as archive:
            for abi in abis:
                for library in libraries:
                    archive.writestr(f'lib/{abi}/{library}', b'so')
            archive.writestr('classes.dex', payload or name.encode())
        path.with_name(path.name + '.badging').write_text(
            f"package: name='{package}' versionCode='{code}' versionName='{version_name}'\n")
        return path

    def universal(self, code=1312, **kwargs):
        return self.apk(f'universal-{code}.apk', ['armeabi-v7a', 'arm64-v8a', 'x86_64'], code=code, **kwargs)

    def splits(self, code=1312, abis=('armeabi-v7a', 'arm64-v8a', 'x86_64')):
        return self.apk_splits(code, abis)

    def apk_splits(self, code, abis):
        return [self.apk(f'split-{code}-{abi}.apk', [abi], code=code) for abi in abis]

    def publish(self, universal, *extra, code=1312, env=None, check=True):
        command = [sys.executable, str(TOOL), str(universal), str(self.feed),
                   '--base-url', 'https://server.example/updates/android', *extra]
        return subprocess.run(command, capture_output=True, text=True, check=check, env=env or self.env)

    def feed_json(self):
        return json.loads((self.feed / 'update.json').read_text())

    def assertFileEntry(self, entry, name):
        path = self.feed / name
        self.assertTrue(path.is_file(), name)
        self.assertEqual(entry['url'], f'https://server.example/updates/android/{name}')
        self.assertEqual(entry['sha256'], hashlib.sha256(path.read_bytes()).hexdigest())
        self.assertEqual(entry['size'], path.stat().st_size)

    def test_the_universal_file_stays_at_the_top_level_and_splits_are_under_apks(self):
        self.publish(self.universal(), *sum([['--split', str(split)] for split in self.splits()], []))
        feed = self.feed_json()
        self.assertEqual((feed['version_code'], feed['version_name']), (1312, '0.1.1312+abc1234'))
        self.assertFileEntry(feed, 'viptv-1312.apk')
        self.assertEqual(sorted(feed['apks']), ['arm64-v8a', 'armeabi-v7a', 'x86_64'])
        for abi, entry in feed['apks'].items():
            self.assertFileEntry(entry, f'viptv-1312-{abi}.apk')
        self.assertEqual(feed['apks']['arm64-v8a']['size'], (self.feed / 'viptv-1312-arm64-v8a.apk').stat().st_size)
        self.assertNotEqual(feed['sha256'], feed['apks']['arm64-v8a']['sha256'], 'A split is its own file')

    def test_a_universal_build_alone_publishes_a_feed_without_apks(self):
        self.publish(self.universal())
        feed = self.feed_json()
        self.assertNotIn('apks', feed)
        self.assertFileEntry(feed, 'viptv-1312.apk')

    def test_split_apks_from_the_environment_are_published_too(self):
        env = dict(self.env, VIPTV_ANDROID_SPLIT_APKS=os.pathsep.join(str(split) for split in self.splits(abis=('arm64-v8a', 'x86_64'))))
        self.publish(self.universal(), env=env)
        self.assertEqual(sorted(self.feed_json()['apks']), ['arm64-v8a', 'x86_64'])

    def test_old_files_of_every_kind_are_dropped_together(self):
        self.publish(self.universal(1310), *sum([['--split', str(split)] for split in self.splits(1310)], []), code=1310)
        self.publish(self.universal(1311), *sum([['--split', str(split)] for split in self.splits(1311)], []), code=1311)
        self.publish(self.universal(1312), *sum([['--split', str(split)] for split in self.splits(1312, abis=('arm64-v8a',))], []), code=1312)
        self.assertEqual(sorted(path.name for path in self.feed.iterdir()), [
            'update.json',
            'viptv-1311-arm64-v8a.apk', 'viptv-1311-armeabi-v7a.apk', 'viptv-1311-x86_64.apk', 'viptv-1311.apk',
            'viptv-1312-arm64-v8a.apk', 'viptv-1312.apk'])
        feed = self.feed_json()
        self.assertEqual(feed['version_code'], 1312)
        for name in ('viptv-1312.apk', 'viptv-1312-arm64-v8a.apk'):
            self.assertTrue((self.feed / name).is_file(), 'The feed never names a missing file')

    def test_keep_one_leaves_only_the_newest_version(self):
        self.publish(self.universal(1311), *sum([['--split', str(split)] for split in self.splits(1311)], []), code=1311)
        self.publish(self.universal(1312), '--keep', '1', *sum([['--split', str(split)] for split in self.splits(1312)], []), code=1312)
        self.assertEqual(sorted(path.name for path in self.feed.iterdir()), [
            'update.json',
            'viptv-1312-arm64-v8a.apk', 'viptv-1312-armeabi-v7a.apk', 'viptv-1312-x86_64.apk', 'viptv-1312.apk'])

    def test_publishing_an_older_version_keeps_the_newer_one_and_its_files(self):
        self.publish(self.universal(1312), *sum([['--split', str(split)] for split in self.splits(1312)], []), code=1312)
        self.publish(self.universal(1311), '--keep', '1', code=1311)
        self.assertEqual(sorted(path.name for path in self.feed.iterdir()), [
            'update.json',
            'viptv-1311.apk',
            'viptv-1312-arm64-v8a.apk', 'viptv-1312-armeabi-v7a.apk', 'viptv-1312-x86_64.apk', 'viptv-1312.apk'])

    def test_a_universal_that_lacks_a_shipped_abi_is_refused(self):
        restricted = self.apk('restricted.apk', ['x86_64'])
        result = self.publish(restricted, check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('not a universal build', result.stderr)
        self.assertFalse((self.feed / 'update.json').exists())

    def test_a_split_that_packages_several_abis_is_refused(self):
        double = self.apk('double.apk', ['arm64-v8a', 'x86_64'])
        result = self.publish(self.universal(), '--split', str(double), check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('not one shipped ABI', result.stderr)

    def test_a_split_of_another_build_is_refused(self):
        for kwargs in ({'code': 1313}, {'version_name': '0.1.1399+zzzzzzz'}):
            with self.subTest(kwargs=kwargs):
                stale = self.apk(f'stale-{list(kwargs.values())[0]}.apk', ['arm64-v8a'], **kwargs)
                result = self.publish(self.universal(), '--split', str(stale), check=False)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('is version', result.stderr)

    def test_two_splits_for_the_same_abi_are_refused(self):
        first = self.apk('first.apk', ['arm64-v8a'], payload=b'one')
        second = self.apk('second.apk', ['arm64-v8a'], payload=b'two')
        result = self.publish(self.universal(), '--split', str(first), '--split', str(second), check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('two split APKs for arm64-v8a', result.stderr)

    def test_a_split_without_its_engine_or_decoder_is_refused(self):
        missing = self.apk('missing.apk', ['arm64-v8a'], libraries=('libviptv_core.so',))
        result = self.publish(self.universal(), '--split', str(missing), check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('lib/arm64-v8a/libffmpegJNI.so is missing', result.stderr)

    def test_plain_http_is_only_for_loopback(self):
        universal = self.universal()
        refused = subprocess.run([sys.executable, str(TOOL), str(universal), str(self.feed),
                                  '--base-url', 'http://server.example/u'], capture_output=True, text=True, env=self.env)
        self.assertNotEqual(refused.returncode, 0)
        subprocess.run([sys.executable, str(TOOL), str(universal), str(self.feed),
                        '--base-url', 'http://127.0.0.1:8765/u'], capture_output=True, text=True, check=True, env=self.env)

if __name__ == '__main__':
    unittest.main()
