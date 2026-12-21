import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest

TOOL = Path(__file__).parents[1] / 'publish_desktop_update.py'


def app_image(parent, code):
    image = Path(parent) / 'VIPTV-Experiment'
    (image / 'bin').mkdir(parents=True)
    (image / 'lib' / 'app').mkdir(parents=True)
    launcher = image / 'bin' / 'VIPTV-Experiment'
    launcher.write_text('#!/bin/sh\n')
    launcher.chmod(0o755)
    (image / 'lib' / 'app' / 'VIPTV-Experiment.cfg').write_text(
        f'[JavaOptions]\njava-options=-Dviptv.version.code={code}\njava-options=-Dviptv.version.name=0.1.{code}+abc1234\n')
    return image


class PublishDesktopUpdateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.feed = self.root / 'feed'

    def tearDown(self):
        self.temp.cleanup()

    def publish(self, artifact, *extra, check=True):
        return subprocess.run([sys.executable, str(TOOL), str(artifact), str(self.feed),
                               '--base-url', 'https://server.example/updates/desktop/linux-x64', *extra],
                              capture_output=True, text=True, check=check)

    def test_an_app_image_is_packed_with_its_version_and_hash(self):
        self.publish(app_image(self.root / 'n', 1312))
        feed = json.loads((self.feed / 'update.json').read_text())
        archive = self.feed / 'viptv-1312.tar.gz'
        self.assertEqual(feed['version_code'], 1312)
        self.assertEqual(feed['version_name'], '0.1.1312+abc1234')
        self.assertEqual(feed['kind'], 'archive')
        self.assertEqual(feed['url'], 'https://server.example/updates/desktop/linux-x64/viptv-1312.tar.gz')
        self.assertEqual(feed['size'], archive.stat().st_size)
        self.assertEqual(feed['sha256'], hashlib.sha256(archive.read_bytes()).hexdigest())
        with tarfile.open(archive) as packed:
            launcher = packed.getmember('VIPTV-Experiment/bin/VIPTV-Experiment')
            self.assertTrue(launcher.mode & 0o100, 'the launcher stays executable')

    def test_only_the_newest_artifacts_are_kept(self):
        for code in (1310, 1311, 1312):
            self.publish(app_image(self.root / str(code), code))
        self.assertEqual(sorted(p.name for p in self.feed.iterdir()), ['update.json', 'viptv-1311.tar.gz', 'viptv-1312.tar.gz'])

    def test_an_msi_needs_its_version_given(self):
        msi = self.root / 'VIPTV-Experiment-0.1.1312.msi'
        msi.write_bytes(b'msi')
        self.assertNotEqual(self.publish(msi, check=False).returncode, 0)
        self.publish(msi, '--version-code', '1312', '--version-name', '0.1.1312+abc1234')
        feed = json.loads((self.feed / 'update.json').read_text())
        self.assertEqual((feed['kind'], feed['url'].rsplit('/', 1)[1]), ('msi', 'viptv-1312.msi'))

    def test_plain_http_is_only_for_loopback(self):
        image = app_image(self.root / 'n', 1312)
        refused = subprocess.run([sys.executable, str(TOOL), str(image), str(self.feed), '--base-url', 'http://server.example/u'],
                                 capture_output=True, text=True)
        self.assertNotEqual(refused.returncode, 0)
        subprocess.run([sys.executable, str(TOOL), str(image), str(self.feed), '--base-url', 'http://127.0.0.1:8765/u'],
                       capture_output=True, text=True, check=True)

    def test_the_deb_version_rises_with_the_build_so_apt_upgrades(self):
        sys.path.insert(0, str(TOOL.parent))
        try:
            from package_linux import package_version
        finally:
            sys.path.remove(str(TOOL.parent))
        self.assertEqual(package_version(app_image(self.root / 'a', 4219)), '0.1.3219')
        self.assertEqual(package_version(app_image(self.root / 'b', 4220)), '0.1.3220')


if __name__ == '__main__':
    unittest.main()
