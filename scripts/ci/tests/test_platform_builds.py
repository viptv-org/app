import re
import shlex
import unittest
from pathlib import Path

WORKFLOW = Path(__file__).resolve().parents[3] / '.github/workflows/platform-builds.yml'
CONCURRENCY = re.compile(r'^( *)concurrency:\n\1  group: (.+)\n\1  cancel-in-progress: (.+)\n', re.M)


class PlatformBuildsQueueTest(unittest.TestCase):
    def setUp(self):
        head, jobs = WORKFLOW.read_text().split('\njobs:\n')
        self.head = head + '\n'
        self.jobs = dict(re.findall(r'^  ([a-z]+):\n((?:(?:    .*)?\n)+)', jobs, re.M))

    def test_runs_of_main_never_share_a_workflow_group(self):
        _, group, cancel = CONCURRENCY.search(self.head).groups()
        self.assertEqual("kmp-platforms-${{ (inputs.android_only || (inputs.desktop && inputs.desktop != 'none') || github.ref == 'refs/heads/main') && github.run_id || github.ref }}", group)
        self.assertEqual("${{ github.ref != 'refs/heads/main' && !inputs.android_only }}", cancel)

    def test_each_platform_has_its_own_queue_and_finishes_what_it_started(self):
        self.assertEqual({'desktop', 'android', 'web'}, set(self.jobs))
        queues = {name: CONCURRENCY.search(self.jobs[name]).groups()[1:] for name in ('desktop', 'web')}
        self.assertEqual({'desktop': ('kmp-desktop-${{ matrix.os }}-${{ github.ref }}', 'false'),
                          'web': ('kmp-web-${{ github.ref }}', 'false')}, queues)
        self.assertIn('uses: ./.github/workflows/android-release.yml', self.jobs['android'])
        _, group, cancel = CONCURRENCY.search(WORKFLOW.with_name('android-release.yml').read_text()).groups()
        self.assertTrue(group.startswith('android-release-') and group.endswith('github.ref }}'), group)
        self.assertEqual('false', cancel)

    def test_release_limits_both_split_and_file_compression_concurrency(self):
        workflow = WORKFLOW.with_name('android-release.yml').read_text().replace('\\\n', ' ')
        command, = (shlex.split(line) for line in workflow.splitlines() if ':androidApp:assembleRelease' in line)
        self.assertIn('--max-workers=1', command)
        jvm, = (arg.removeprefix('-Dorg.gradle.jvmargs=') for arg in command if arg.startswith('-Dorg.gradle.jvmargs='))
        self.assertIn('-Djava.util.concurrent.ForkJoinPool.common.parallelism=1', shlex.split(jvm))

    def test_the_names_the_installer_publisher_reads(self):
        desktop = self.jobs['desktop']
        self.assertNotRegex(desktop, r'(?m)^    name:')
        self.assertIn('        os: [ubuntu-latest, windows-latest]\n', desktop)
        self.assertIn('          name: desktop-${{ matrix.os }}\n          path: composeApp/build/desktop-release/\n', desktop)
        self.assertLess(desktop.index('tools/check_packaged_version.py'), desktop.index('name: desktop-${{ matrix.os }}'))


if __name__ == '__main__':
    unittest.main()
