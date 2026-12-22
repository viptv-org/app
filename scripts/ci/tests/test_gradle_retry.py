from pathlib import Path
import os
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
RETRY = ROOT / 'scripts/ci/gradle-retry.sh'

RATE_LIMIT = """\
FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':composeApp:downloadKotlinNativeDistribution'.
> Could not resolve all files for configuration ':composeApp:detachedConfiguration3'.
   > Could not resolve org.jetbrains.kotlin:kotlin-native-prebuilt:2.4.21.
     > Could not get resource 'https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.4.21/kotlin-native-prebuilt-2.4.21.pom'.
        > Could not GET 'https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-native-prebuilt/2.4.21/kotlin-native-prebuilt-2.4.21.pom'. Received status code 429 from server: Too Many Requests

* Try:
> Run with --stacktrace option to get the stack trace.
"""

DISABLED_REPOSITORY = """\
* What went wrong:
Could not resolve all files for configuration ':composeApp:desktopTestRuntimeClasspath'.
> Could not resolve org.jetbrains.skiko:skiko-awt-runtime-linux-x64:0.9.41.
   > Repository 'MavenRepo' is disabled due to earlier error:
       Could not GET 'https://repo.maven.apache.org/maven2/org/jetbrains/skiko/skiko-awt-runtime-linux-x64/0.9.41/skiko-awt-runtime-linux-x64-0.9.41.pom'.
          > Read timed out

* Try:
"""

TEST_FAILURE = """\
FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':composeApp:desktopTest'.
> There were failing tests. See the report at: file:///work/composeApp/build/reports/tests/desktopTest/index.html
   > Read timed out while polling the fixture about:blank

* Try:
"""

COMPILE_ERROR = """\
* What went wrong:
Compilation error. See log for more details
"""


class ClassifyTest(unittest.TestCase):
    def classify(self, log):
        with tempfile.NamedTemporaryFile('w', suffix='.log', delete=False) as handle:
            handle.write(log)
            path = handle.name
        self.addCleanup(os.unlink, path)
        result = subprocess.run(['bash', str(RETRY), '--classify', path], text=True, capture_output=True)
        return result.returncode == 0

    def test_rate_limited_metadata_is_retryable(self):
        self.assertTrue(self.classify(RATE_LIMIT))

    def test_a_disabled_repository_after_a_timeout_is_retryable(self):
        self.assertTrue(self.classify(DISABLED_REPOSITORY))

    def test_failing_tests_are_never_retried(self):
        self.assertFalse(self.classify(TEST_FAILURE))

    def test_compile_errors_are_never_retried(self):
        self.assertFalse(self.classify(COMPILE_ERROR))

    def test_an_empty_log_is_never_retried(self):
        self.assertFalse(self.classify(''))


class RetryLoopTest(unittest.TestCase):
    def stub(self, body):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        stub = directory / 'gradlew'
        stub.write_text(body)
        stub.chmod(0o755)
        (directory / 'calls.txt').write_text('')
        return directory, stub

    def run_retry(self, directory, stub, **env):
        log = directory / 'log.txt'
        result = subprocess.run(['bash', str(RETRY), str(stub)], cwd=directory,
                                env=dict(os.environ, CI_GRADLE_LOG=str(log), CI_GRADLE_BACKOFF='0', **env),
                                text=True, capture_output=True)
        return result, (directory / 'calls.txt').read_text().splitlines(), log

    def test_a_429_on_the_first_attempt_is_rerun(self):
        directory, stub = self.stub(
            '#!/usr/bin/env bash\nprintf "%s\\n" "$*" >> calls.txt\n'
            'if [[ $(wc -l < calls.txt) == 1 ]]; then\n'
            f'  cat <<\'LOG\'\n{RATE_LIMIT}LOG\n  exit 1\n'
            'fi\n')
        result, calls, log = self.run_retry(directory, stub, CI_GRADLE_ATTEMPTS='3')
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(2, len(calls))
        self.assertIn('retrying in 0s (attempt 2 of 3)', result.stderr)

    def test_a_failing_test_is_reported_after_one_attempt(self):
        directory, stub = self.stub(
            '#!/usr/bin/env bash\nprintf "%s\\n" "$*" >> calls.txt\n'
            f'  cat <<\'LOG\'\n{TEST_FAILURE}LOG\n  exit 1\n')
        result, calls, _ = self.run_retry(directory, stub)
        self.assertEqual(1, result.returncode)
        self.assertEqual(1, len(calls))

    def test_the_attempt_budget_is_bounded(self):
        directory, stub = self.stub(
            '#!/usr/bin/env bash\nprintf "%s\\n" "$*" >> calls.txt\n'
            f'  cat <<\'LOG\'\n{RATE_LIMIT}LOG\n  exit 1\n')
        result, calls, log = self.run_retry(directory, stub, CI_GRADLE_ATTEMPTS='2')
        self.assertEqual(1, result.returncode)
        self.assertEqual(2, len(calls))
        self.assertIn('429', log.read_text())

    def test_a_green_build_runs_once(self):
        directory, stub = self.stub('#!/usr/bin/env bash\nprintf "%s\\n" "$*" >> calls.txt\n')
        result, calls, _ = self.run_retry(directory, stub)
        self.assertEqual(0, result.returncode)
        self.assertEqual(1, len(calls))


class WorkflowCoverageTest(unittest.TestCase):
    def gradle_lines(self, path):
        return [line for line in path.read_text().splitlines() if re.search(r'(^|[\s;&|(])\./gradlew\b', line)]

    def test_every_workflow_gradle_invocation_goes_through_the_retry_wrapper(self):
        for workflow in sorted((ROOT / '.github/workflows').glob('*.yml')):
            for line in self.gradle_lines(workflow):
                with self.subTest(workflow=workflow.name, line=line.strip()):
                    self.assertIn('scripts/ci/gradle-retry.sh ./gradlew', line)

    def test_the_ios_app_build_goes_through_the_retry_wrapper(self):
        for line in self.gradle_lines(ROOT / 'tools/build_ios_app.sh'):
            with self.subTest(line=line.strip()):
                self.assertIn('scripts/ci/gradle-retry.sh ./gradlew', line)

    def test_the_baseline_profile_run_goes_through_the_retry_wrapper(self):
        lines = self.gradle_lines(ROOT / 'tools/baseline_profile_ci.sh')
        self.assertTrue(lines)
        for line in lines:
            with self.subTest(line=line.strip()):
                self.assertIn('scripts/ci/gradle-retry.sh ./gradlew', line)

    def test_the_desktop_shard_runner_goes_through_the_retry_wrapper(self):
        retry = (ROOT / 'scripts/ci/desktop-test-retry.sh').read_text()
        self.assertIn('gradle-retry.sh" ./gradlew', retry)


if __name__ == '__main__':
    unittest.main()