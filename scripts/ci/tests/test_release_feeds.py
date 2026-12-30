import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/ci/publish-release-feeds.sh'
WORKFLOWS = ROOT / '.github/workflows'

GH = r'''#!/usr/bin/env python3
import os, shutil, sys
from pathlib import Path
store = Path(os.environ['FAKE_RELEASES'])
command, tag, *rest = sys.argv[2:]
with open(store / 'calls', 'a') as calls:
    calls.write(f'{command} {tag}\n')
release = store / tag
if command == 'create':
    release.mkdir()
if not release.is_dir():
    sys.exit('release not found')
if command == 'view':
    print('\n'.join(sorted(path.name for path in release.iterdir())))
elif command == 'download':
    name = rest[rest.index('--pattern') + 1] if '--pattern' in rest else '*'
    for path in release.glob(name):
        shutil.copy(path, rest[rest.index('--dir') + 1])
else:
    for path in rest:
        if path.endswith('.json'):
            shutil.copy(path, release)
'''
CURL = r'''#!/usr/bin/env python3
import os, sys
from pathlib import Path
from urllib.parse import unquote
url = next(value for value in sys.argv if value.startswith('https://'))
path = Path(os.environ['FAKE_RELEASES']) / unquote(url.split('/releases/download/')[1])
if not path.is_file():
    sys.exit(22)
if '-fsSL' in sys.argv:
    sys.stdout.buffer.write(path.read_bytes())
'''


class PublishReleaseFeedsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.releases, tools = self.root / 'releases', self.root / 'bin'
        self.releases.mkdir()
        tools.mkdir()
        for name, text in (('gh', GH), ('curl', CURL)):
            (tools / name).write_text(text)
            (tools / name).chmod(0o755)
        self.env = dict(os.environ, PATH=f'{tools}{os.pathsep}{os.environ["PATH"]}', FAKE_RELEASES=str(self.releases),
                        GH_REPO='owner/app', GITHUB_SERVER_URL='https://git.example')
        self.sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        self.count = int(subprocess.check_output(['git', 'rev-list', '--count', 'HEAD'], cwd=ROOT, text=True))
        shallow = subprocess.check_output(['git', 'rev-parse', '--is-shallow-repository'], cwd=ROOT, text=True).strip()
        if shallow != 'false':
            self.skipTest('the version of a commit needs the full history')
        self.release = self.releases / self.sha
        self.release.mkdir()
        short = subprocess.check_output(['git', 'rev-parse', '--short=7', 'HEAD'], cwd=ROOT, text=True).strip()
        self.asset = f'viptv-desktop-native-windows-x64-0.1.{self.count}+{short}.msi'
        (self.release / self.asset).write_bytes(b'installer')

    def publish(self, tag=None, work='work'):
        return subprocess.run(['bash', str(SCRIPT), tag or self.sha, str(self.root / work)], cwd=ROOT, env=self.env, capture_output=True, text=True)

    def feed(self):
        return json.loads((self.releases / 'update-feed/update-windows-x64.json').read_text())

    def test_the_first_release_creates_the_feed_and_later_ones_replace_it(self):
        result = self.publish()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(1000 + self.count, self.feed()['version_code'])
        self.assertEqual(f'https://git.example/owner/app/releases/download/{self.sha}/{self.asset.replace("+", "%2B")}', self.feed()['url'])
        (self.releases / 'update-feed/update-windows-x64.json').write_text('{"version_code": 1}')
        self.assertEqual(0, self.publish(work='again').returncode)
        self.assertEqual(1000 + self.count, self.feed()['version_code'])
        self.assertEqual(1, (self.releases / 'calls').read_text().count('create update-feed'))

    def test_an_older_release_leaves_the_feed_alone(self):
        (self.releases / 'update-feed').mkdir()
        (self.releases / 'update-feed/update-windows-x64.json').write_text('{"version_code": 999999}')
        result = self.publish()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(999999, self.feed()['version_code'])
        self.assertNotIn('upload', (self.releases / 'calls').read_text())

    def test_a_release_that_fails_its_checks_publishes_nothing(self):
        (self.release / 'viptv-desktop-native-windows-arm64.msi').write_bytes(b'unknown')
        self.assertNotEqual(0, self.publish().returncode)
        self.assertFalse((self.releases / 'update-feed').exists())

    def test_the_feed_release_is_never_its_own_source(self):
        self.assertEqual(2, self.publish('update-feed').returncode)


class ReleaseFeedWorkflowTest(unittest.TestCase):
    def test_it_runs_for_published_releases_but_not_for_the_feed_itself(self):
        workflow = (WORKFLOWS / 'release-feed.yml').read_text()
        self.assertIn('  release:\n    types: [published]\n', workflow)
        self.assertIn("if: github.event.release.tag_name != 'update-feed'\n", workflow)
        self.assertIn('fetch-depth: 0\n', workflow)
        self.assertNotRegex(workflow, r'run:.*\$\{\{')

    def test_release_builds_are_given_the_address_the_feed_is_published_at(self):
        self.assertIn('feed_tag=${VIPTV_FEED_TAG:-update-feed}\n', SCRIPT.read_text())
        address = '"-Pviptv.updateFallback=$GITHUB_SERVER_URL/$GITHUB_REPOSITORY/releases/download/update-feed/update-%s.json"'
        for name, slug in (('android-release.yml', 'android'), ('platform-builds.yml', '{slug}')):
            with self.subTest(name):
                self.assertEqual([address % slug], re.findall(r'"-Pviptv\.updateFallback=[^"]*"', (WORKFLOWS / name).read_text()))


if __name__ == '__main__':
    unittest.main()
