import importlib.util
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/ci/ios-run-needed.py'
spec = importlib.util.spec_from_file_location('ios_run_needed', SCRIPT)
ios = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ios)

COMMON = 'composeApp/src/commonMain/kotlin/org/viptv/app/App.kt'
IOS_MAIN = 'composeApp/src/iosMain/kotlin/org/viptv/app/MainViewController.kt'


class PathTest(unittest.TestCase):
    def test_paths_that_can_behave_differently_on_ios_need_the_run(self):
        for path in (IOS_MAIN, 'composeApp/src/iosSimulatorArm64Test/kotlin/org/viptv/app/player/AVPlayerFillTest.kt',
                     'composeApp/src/iosArm64Main/kotlin/New.kt', 'iosApp/Info.plist', 'iosApp/Sources/VIPTVApp.swift',
                     'native/adapters/ios/viptv_core.swift', 'build.gradle.kts', 'settings.gradle.kts', 'composeApp/build.gradle.kts',
                     'gradle.properties', 'gradle/wrapper/gradle-wrapper.properties', '.github/workflows/ios-simulator.yml',
                     'tools/build_ios_app.sh', 'scripts/ci/ios-run-needed.py'):
            with self.subTest(path):
                self.assertTrue(ios.differs_on_ios(path))

    def test_paths_the_linux_checks_cover_do_not(self):
        for path in (COMMON, 'composeApp/src/commonTest/kotlin/AppTest.kt', 'composeApp/src/androidMain/kotlin/A.kt',
                     'composeApp/src/desktopMain/kotlin/A.kt', 'composeApp/src/wasmJsMain/kotlin/A.kt',
                     'composeApp/src/nativePlayerMain/kotlin/A.kt', 'androidApp/src/main/AndroidManifest.xml', 'native/core',
                     '.github/workflows/app-checks.yml', 'AGENTS.md', 'scripts/ci/tests/test_macos_run.py', 'docs/iosApp/notes.md'):
            with self.subTest(path):
                self.assertFalse(ios.differs_on_ios(path))


class SourceTest(unittest.TestCase):
    def test_every_listed_path_exists(self):
        for path in (*ios.FILES, 'iosApp', 'composeApp/src/iosMain', 'native/adapters/ios', 'gradle'):
            with self.subTest(path):
                self.assertTrue((ROOT / path).exists())

    def test_every_repository_file_the_macos_job_uses_is_listed(self):
        workflow = (ROOT / '.github/workflows/ios-simulator.yml').read_text()
        build = (ROOT / 'tools/build_ios_app.sh').read_text()
        job = workflow[workflow.index('\n  ios-simulator:\n'):]
        used = set(re.findall(r'(?:scripts|tools|iosApp|composeApp)/[\w./-]+\.\w+', job + build))
        used = {path for path in used if (ROOT / path).is_file() and '/build/' not in path}
        self.assertLessEqual({'tools/build_ios_app.sh', 'scripts/ci/gradle-retry.sh', 'scripts/ci/macos-run.py', 'iosApp/Info.plist'}, used)
        for path in sorted(used):
            with self.subTest(path):
                self.assertTrue(ios.differs_on_ios(path))

    def test_native_core_is_listed_once_ios_links_it(self):
        gradle = (ROOT / 'composeApp/build.gradle.kts').read_text()
        wiring = re.search(r'val iosMain by creating \{\n(.*?)\n        \}\n', gradle, re.S).group(1)
        wiring += (ROOT / 'iosApp/Package.swift').read_text() + (ROOT / 'tools/build_ios_app.sh').read_text()
        linked = 'native/core' in wiring or 'nativePlayerMain' in wiring or 'adapters/ios' in wiring
        self.assertEqual(linked, ios.differs_on_ios('native/core'))


class DecisionTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name, 'repo')
        self.root.mkdir()
        self.git('init', '--quiet', '--initial-branch', 'edge')
        self.commit(COMMON, IOS_MAIN, 'iosApp/Info.plist')
        self.git('switch', '--quiet', '--create', 'topic')

    def git(self, *args):
        identity = ('-c', 'user.name=test', '-c', 'user.email=test@example.test', '-c', 'commit.gpgsign=false')
        return subprocess.run(['git', '-C', str(self.root), *identity, *args], check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, *paths):
        for path in paths:
            file = self.root / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text((file.read_text() if file.exists() else '') + f'{path} {len(paths)}\n')
        self.git('add', '--all')
        self.git('commit', '--quiet', '--message', 'change')

    def on_edge(self, *paths):
        self.git('switch', '--quiet', 'edge')
        self.commit(*paths)
        self.git('switch', '--quiet', 'topic')

    def decide(self):
        head = self.git('rev-parse', 'topic')
        self.git('switch', '--quiet', '--detach', 'edge')
        self.git('merge', '--quiet', '--no-ff', '--message', 'merge', head)
        try:
            return ios.decide(self.root, head)
        finally:
            self.git('switch', '--quiet', 'topic')

    def test_a_shared_change_needs_no_run_and_an_ios_change_does(self):
        self.commit(COMMON)
        self.assertEqual((False, 'the Linux checks cover everything this pull request changes (files: 1)'), self.decide())
        self.commit(IOS_MAIN)
        needed, reason = self.decide()
        self.assertTrue(needed)
        self.assertIn(IOS_MAIN, reason)
        self.assertNotIn(COMMON, reason)

    def test_an_ios_change_on_edge_does_not_count_for_the_pull_request(self):
        self.commit(COMMON)
        self.on_edge('iosApp/Info.plist')
        self.assertFalse(self.decide()[0])
        self.git('merge', '--quiet', '--no-ff', '--message', 'update', 'edge')
        self.assertFalse(self.decide()[0])
        self.on_edge(IOS_MAIN)
        self.assertFalse(self.decide()[0])

    def test_an_ios_change_still_counts_after_edge_is_merged_in(self):
        self.commit(IOS_MAIN)
        self.on_edge(COMMON)
        self.git('merge', '--quiet', '--no-ff', '--message', 'update', 'edge')
        self.assertTrue(self.decide()[0])

    def test_moving_a_file_out_of_the_ios_sources_or_deleting_it_needs_the_run(self):
        self.git('mv', IOS_MAIN, 'composeApp/src/commonMain/kotlin/Moved.kt')
        self.git('commit', '--quiet', '--message', 'move')
        self.assertTrue(self.decide()[0])
        self.git('reset', '--quiet', '--hard', 'edge')
        self.git('rm', '--quiet', 'iosApp/Info.plist')
        self.git('commit', '--quiet', '--message', 'delete')
        self.assertTrue(self.decide()[0])

    def test_an_unreadable_pull_request_gets_the_run(self):
        self.commit(COMMON)
        head = self.git('rev-parse', 'topic')
        self.assertFalse(self.decide()[0])
        self.git('switch', '--quiet', '--detach', 'edge')
        self.git('merge', '--quiet', '--no-ff', '--message', 'merge', head)
        shallow = self.root.parent / 'shallow'
        subprocess.run(['git', 'clone', '--quiet', '--depth', '1', f'file://{self.root}', str(shallow)], check=True, capture_output=True)
        cases = {'shallow checkout': (shallow, head), 'no repository': (self.root.parent, head)}
        for name, (root, sha) in cases.items():
            with self.subTest(name):
                needed, reason = ios.decide(root, sha)
                self.assertTrue(needed)
                self.assertIn('cannot tell', reason)
        self.git('switch', '--quiet', 'topic')
        self.assertTrue(ios.decide(self.root, head)[0])

    def test_a_checkout_of_another_head_gets_the_run(self):
        self.commit(COMMON)
        earlier = self.git('rev-parse', 'topic')
        self.commit(IOS_MAIN)
        self.git('switch', '--quiet', '--detach', 'edge')
        self.git('merge', '--quiet', '--no-ff', '--message', 'merge', 'topic')
        needed, reason = ios.decide(self.root, earlier)
        self.assertTrue(needed)
        self.assertIn('cannot tell', reason)

    def test_a_pull_request_without_changes_gets_the_run(self):
        self.git('commit', '--quiet', '--allow-empty', '--message', 'empty')
        self.assertTrue(self.decide()[0])

    def test_the_command_reports_the_reason_and_writes_the_output(self):
        self.commit(COMMON)
        head = self.git('rev-parse', 'topic')
        self.git('switch', '--quiet', '--detach', 'edge')
        self.git('merge', '--quiet', '--no-ff', '--message', 'merge', head)
        out = self.root.parent / 'output'
        for sha, line, output in ((head, 'iOS simulator run not needed: the Linux checks cover everything', 'run=false\n'),
                                  ('0' * 40, 'iOS simulator run needed: cannot tell', 'run=true\n')):
            with self.subTest(output):
                out.unlink(missing_ok=True)
                result = subprocess.run([sys.executable, str(SCRIPT), '--root', str(self.root), '--head', sha, '--out', str(out)],
                                        check=True, capture_output=True, text=True)
                self.assertIn(line, result.stdout)
                self.assertEqual(output, out.read_text())


class WorkflowTest(unittest.TestCase):
    DECISION = 'run: python3 scripts/ci/ios-run-needed.py --head "$HEAD_SHA" --out "$GITHUB_OUTPUT"'

    def job(self, workflow, name):
        text = (ROOT / '.github/workflows' / workflow).read_text()
        return re.search(rf'^  {name}:\n(.*?)(?=^  [\w-]+:\n|\Z)', text, re.M | re.S).group(1)

    def test_both_workflows_ask_the_same_question_of_the_whole_history(self):
        for workflow, job in (('ios-simulator.yml', 'plan'), ('app-checks.yml', 'ios-simulator')):
            with self.subTest(workflow):
                text = self.job(workflow, job)
                self.assertIn(f"id: pull-request\n        if: github.event_name == 'pull_request'\n", text)
                self.assertIn(self.DECISION, text)
                self.assertRegex(text, r'HEAD_SHA: \$\{\{ github\.event\.pull_request\.head\.sha ')
                self.assertRegex(text, r'uses: actions/checkout@v7\n        with:\n          fetch-depth: 0\n')
                self.assertNotIn(' ref:', text)

    def test_only_a_clear_no_skips_the_macos_job_or_the_wait(self):
        self.assertIn('run: ${{ steps.pull-request.outputs.run || steps.main.outputs.run }}', self.job('ios-simulator.yml', 'plan'))
        self.assertIn("if: ${{ !cancelled() && needs.plan.outputs.run != 'false' }}", self.job('ios-simulator.yml', 'ios-simulator'))
        wait = self.job('app-checks.yml', 'ios-simulator')
        self.assertRegex(wait, r"- name: Check for the simulator job or its result\n        if: steps\.pull-request\.outputs\.run != 'false'\n")
        self.assertIn("needs.decide.outputs.run != 'false'", wait)
        self.assertIn("needs.desktop-test.result == 'success'", wait)

    def test_an_edge_push_and_a_manual_run_never_ask_whether_the_run_is_needed(self):
        condition = re.search(r'^    if: (.+)$', self.job('ios-simulator.yml', 'plan'), re.M).group(1)
        self.assertEqual("github.event_name == 'pull_request' || (github.event_name == 'push' && github.ref == 'refs/heads/main')", condition)

    def test_the_linux_ios_compile_runs_for_every_pull_request(self):
        condition = re.search(r'^    if: (.+)$', self.job('app-checks.yml', 'compile-ios'), re.M).group(1)
        self.assertIn("needs.decide.outputs.run != 'false'", condition)
        self.assertIn('!cancelled()', condition)
        self.assertNotIn('pull_request', condition)


if __name__ == '__main__':
    unittest.main()
