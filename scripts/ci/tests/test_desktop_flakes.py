import importlib.util
from pathlib import Path
import tempfile
import unittest


spec = importlib.util.spec_from_file_location("flakes", Path(__file__).parents[1] / "desktop-flakes.py")
flakes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(flakes)

RESULTS = """<testsuite name="org.viptv.app.CastTest">
  <testcase name="steady[desktop]" classname="org.viptv.app.CastTest" time="0.1"/>
  <testcase name="racy[desktop]" classname="org.viptv.app.CastTest" time="0.4">
    <flakyFailure message="expected:&lt;1&gt; but was:&lt;2&gt;&#10;second line" type="java.lang.AssertionError">trace</flakyFailure>
  </testcase>
  <testcase name="broken[desktop]" classname="org.viptv.app.CastTest" time="0.4">
    <failure message="always" type="java.lang.AssertionError">trace</failure>
    <rerunFailure message="always" type="java.lang.AssertionError">trace</rerunFailure>
  </testcase>
</testsuite>
"""


class FlakeReportTest(unittest.TestCase):
    def results(self):
        directory = tempfile.TemporaryDirectory()
        shard = Path(directory.name) / "desktop-test-results-3"
        shard.mkdir()
        (shard / "TEST-org.viptv.app.CastTest.xml").write_text(RESULTS)
        self.addCleanup(directory.cleanup)
        return Path(directory.name)

    def test_only_tests_that_passed_after_a_retry_are_flakes(self):
        found = flakes.flakes_in(self.results())
        self.assertEqual(["org.viptv.app.CastTest.racy[desktop]"], list(found))
        self.assertEqual({"retries": 1, "message": "expected:<1> but was:<2>"}, found["org.viptv.app.CastTest.racy[desktop]"])

    def test_summary_names_flakes_timeouts_and_leaks(self):
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            (reports / "timeouts").mkdir()
            (reports / "timeouts" / "org.viptv.app.HangTest.hangs.txt").write_text("dump")
            (reports / "leaks").mkdir()
            (reports / "leaks" / "org.viptv.app.LeakTest.leaks.txt").write_text("leak")
            text = flakes.summary(flakes.flakes_in(self.results()), flakes.guardrail_reports(reports), "Shard 3")
        self.assertIn("| `org.viptv.app.CastTest.racy[desktop]` | 1 |", text)
        self.assertNotIn("broken", text)
        self.assertIn("- `org.viptv.app.HangTest.hangs`", text)
        self.assertIn("- `org.viptv.app.LeakTest.leaks`", text)

    def test_a_clean_run_says_so(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertIn("No test needed a retry.", flakes.summary(flakes.flakes_in(directory), {}, "Shard 0"))


class MergedRerunResultsTest(unittest.TestCase):
    def test_a_flake_passes_the_shard_and_a_repeated_failure_fails_it(self):
        spec = importlib.util.spec_from_file_location("regression", Path(__file__).parents[1] / "desktop-regression.py")
        regression = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(regression)
        with tempfile.TemporaryDirectory() as directory:
            (Path(directory) / "TEST-org.viptv.app.CastTest.xml").write_text(RESULTS)
            result = regression.test_results(Path(directory), ["org.viptv.app.CastTest"])
            self.assertEqual({"tests": 3, "skipped": 0, "failed": 1}, result["classes"]["org.viptv.app.CastTest"])
            (Path(directory) / "TEST-org.viptv.app.CastTest.xml").write_text(RESULTS.replace(
                '<failure message="always" type="java.lang.AssertionError">trace</failure>', ''))
            self.assertTrue(regression.test_results(Path(directory), ["org.viptv.app.CastTest"])["passed"])


if __name__ == "__main__":
    unittest.main()
