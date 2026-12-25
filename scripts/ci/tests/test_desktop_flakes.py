import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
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
            (reports / "crashes").mkdir()
            (reports / "crashes" / "org.viptv.app.CrashTest.crashes.txt").write_text("crash")
            text = flakes.summary(flakes.flakes_in(self.results()), flakes.guardrail_reports(reports), "Shard 3")
        self.assertIn("| `org.viptv.app.CastTest.racy[desktop]` | 1 |", text)
        self.assertNotIn("broken", text)
        self.assertIn("- `org.viptv.app.HangTest.hangs`", text)
        self.assertIn("- `org.viptv.app.LeakTest.leaks`", text)
        self.assertIn("- `org.viptv.app.CrashTest.crashes`", text)

    def test_failed_cases_of_one_test_are_rerun_as_that_test(self):
        with tempfile.TemporaryDirectory() as directory:
            (Path(directory) / "TEST-org.viptv.app.WalkTest.xml").write_text("""<testsuite name="org.viptv.app.WalkTest">
              <testcase name="opens[Home][desktop]" classname="org.viptv.app.WalkTest"><failure message="boom"/></testcase>
              <testcase name="opens[My List][desktop]" classname="org.viptv.app.WalkTest"><failure message="boom"/></testcase>
              <testcase name="opens[Search][desktop]" classname="org.viptv.app.WalkTest"/>
              <testcase name="closes[desktop]" classname="org.viptv.app.WalkTest"><failure message="boom"/></testcase>
            </testsuite>""")
            self.assertEqual(["org.viptv.app.WalkTest.opens", "org.viptv.app.WalkTest.closes"], flakes.failed_tests(directory))

    def test_a_clean_run_says_so(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertIn("No test needed a retry.", flakes.summary(flakes.flakes_in(directory), {}, "Shard 0"))


ROOT = Path(__file__).resolve().parents[3]

FAKE_GRADLE = textwrap.dedent("""\
    #!/usr/bin/env bash
    printf '%s\\n' "$*" >> calls.txt
    out=composeApp/build/test-results/desktopTest
    rm -rf "$out" && mkdir -p "$out"
    round=$(wc -l < calls.txt)
    case "$MODE:$round" in
      flaky:1|broken:*) result='<failure message="boom" type="java.lang.AssertionError">trace</failure>' ;;
      *) result='' ;;
    esac
    if [[ $round == 1 ]]; then
      steady='<testcase name="steady[desktop]" classname="org.viptv.app.CastTest" time="0.1"/>'
    else
      steady=''
    fi
    if [[ $MODE == leak && $round == 1 ]]; then
      mkdir -p composeApp/build/reports/test-guardrails/leaks
      touch composeApp/build/reports/test-guardrails/leaks/org.viptv.app.CastTest.racy.txt
      result='<failure message="boom" type="java.lang.AssertionError">trace</failure>'
    fi
    if [[ $MODE == crash && $round == 1 ]]; then
      mkdir -p composeApp/build/reports/test-guardrails/crashes
      touch composeApp/build/reports/test-guardrails/crashes/org.viptv.app.CastTest.racy.txt
      result='<failure message="boom" type="java.lang.AssertionError">trace</failure>'
    fi
    cat > "$out/TEST-org.viptv.app.CastTest.xml" <<XML
    <testsuite name="org.viptv.app.CastTest" tests="2" failures="1" errors="0">
      $steady
      <testcase name="racy[desktop]" classname="org.viptv.app.CastTest" time="0.4">$result</testcase>
    </testsuite>
    XML
    [[ -z $result ]]
""")


class RetryScriptTest(unittest.TestCase):
    def run_script(self, mode):
        directory = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, directory)
        (directory / "scripts/ci").mkdir(parents=True)
        shutil.copy(ROOT / "scripts/ci/desktop-flakes.py", directory / "scripts/ci")
        (directory / "gradlew").write_text(FAKE_GRADLE)
        (directory / "gradlew").chmod(0o755)
        (directory / "filters.txt").write_text("org.viptv.app.CastTest\n")
        result = subprocess.run([str(ROOT / "scripts/ci/desktop-test-retry.sh"), "filters.txt", "--max-workers=4"],
                                cwd=directory, env=dict(os.environ, MODE=mode), text=True, capture_output=True)
        calls = (directory / "calls.txt").read_text().splitlines()
        return result, calls, directory / "composeApp/build/test-results/desktopTest"

    def test_a_test_that_passes_on_its_rerun_passes_the_run_as_a_flake(self):
        result, calls, results = self.run_script("flaky")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, len(calls))
        self.assertEqual("--max-workers=4 :composeApp:desktopTest --tests org.viptv.app.CastTest.racy", calls[1])
        self.assertEqual("--max-workers=4 :composeApp:desktopTest --tests org.viptv.app.CastTest", calls[0])
        self.assertEqual(["org.viptv.app.CastTest.racy[desktop]"], list(flakes.flakes_in(results)))
        self.assertIn("steady[desktop]", (results / "TEST-org.viptv.app.CastTest.xml").read_text())

    def test_a_test_that_fails_twice_fails_the_run(self):
        result, calls, results = self.run_script("broken")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(2, len(calls))
        self.assertEqual({}, flakes.flakes_in(results))

    def test_a_leak_is_never_retried(self):
        result, calls, _ = self.run_script("leak")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(calls))

    def test_an_uncaught_exception_is_never_retried(self):
        result, calls, _ = self.run_script("crash")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(1, len(calls))

    def test_a_green_run_runs_once(self):
        result, calls, _ = self.run_script("green")
        self.assertEqual(0, result.returncode)
        self.assertEqual(1, len(calls))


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
