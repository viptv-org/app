import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'scripts/ci/android-host-tests.py'

spec = importlib.util.spec_from_file_location('host_tests', SCRIPT)
host_tests = importlib.util.module_from_spec(spec)
spec.loader.exec_module(host_tests)


def suite(path, tests, failures=0, skipped=0, seconds=10.0):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        f'<testsuite name="{path.stem}" tests="{tests}" skipped="{skipped}" failures="{failures}" '
        f'errors="0" time="{seconds}"></testsuite>')


class CountsTest(unittest.TestCase):
    def results(self):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        return directory

    def test_counts_add_across_suites(self):
        directory = self.results()
        suite(directory / 'TEST-a.xml', 3, failures=1, seconds=2.5)
        suite(directory / 'TEST-b.xml', 5, skipped=2, seconds=4.0)
        total = host_tests.counts(directory)
        self.assertEqual(2, total['classes'])
        self.assertEqual(8, total['tests'])
        self.assertEqual(1, total['failures'])
        self.assertEqual(2, total['skipped'])
        self.assertAlmostEqual(6.5, total['seconds'])

    def test_an_empty_results_directory_holds_no_tests(self):
        self.assertEqual(0, host_tests.counts(self.results())['tests'])


class SummaryTest(unittest.TestCase):
    def test_the_summary_reports_the_count_and_both_durations(self):
        text, ran = host_tests.summary(
            {'tests': 292, 'classes': 49, 'failures': 0, 'errors': 0, 'skipped': 0, 'seconds': 86.4},
            Path('composeApp/build/test-results/testAndroidHostTest'), job_seconds=252)
        self.assertTrue(ran)
        self.assertIn('| Tests | Classes | Failed | Skipped | Test time | Job time |', text)
        self.assertIn('| 292 | 49 | 0 | 0 | 1m 26s | 4m 12s |', text)

    def test_zero_tests_is_a_failure_and_names_the_directory(self):
        text, ran = host_tests.summary(
            {'tests': 0, 'classes': 0, 'failures': 0, 'errors': 0, 'skipped': 0, 'seconds': 0.0},
            Path('composeApp/build/test-results/testAndroidHostTest'))
        self.assertFalse(ran)
        self.assertIn('ran no test', text)
        self.assertIn('composeApp/build/test-results/testAndroidHostTest', text)


class CommandTest(unittest.TestCase):
    def run_script(self, results, **env):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        summary = directory / 'summary.md'
        result = subprocess.run(
            ['python3', str(SCRIPT), 'summary', '--results', str(results)],
            env=dict(os.environ, GITHUB_STEP_SUMMARY=str(summary), **env),
            text=True, capture_output=True)
        return result, summary

    def test_results_are_summarised_and_appended_to_the_step_summary(self):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        suite(directory / 'TEST-a.xml', 4, seconds=12.0)
        result, summary = self.run_script(directory, HOST_TEST_SECONDS='90')
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('| 4 | 1 | 0 | 0 | 12s | 1m 30s |', summary.read_text())

    def test_zero_tests_fails_the_step(self):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        result, _ = self.run_script(directory)
        self.assertEqual(1, result.returncode)
        self.assertIn('ran no test', result.stdout)


if __name__ == '__main__':
    unittest.main()