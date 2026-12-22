import importlib.util
import json
from pathlib import Path
import unittest
from unittest import mock

spec = importlib.util.spec_from_file_location("baseline_profile_issue", Path(__file__).parents[1] / "baseline-profile-issue.py")
issue = importlib.util.module_from_spec(spec)
spec.loader.exec_module(issue)

STALE = "baseline profile is stale: 1001 commits"


def needs(**results):
    return {name: {"result": results.get(name, "success"), "outputs": {}} for name in ("tv", "phone", "merge")}


class BaselineProfileIssueTest(unittest.TestCase):
    def report(self, warnings=(), errors=(), open_issues=(), **results):
        calls = []

        def gh(*args):
            calls.append(args)
            return json.dumps(list(open_issues)) if args[:2] == ("issue", "list") else ""

        with mock.patch.object(issue, "gh", gh), \
                mock.patch.object(issue.checker, "check", return_value=(list(errors), list(warnings), {})):
            issue.report(Path("."), needs(**results), "owner/app", "42", "https://example.invalid/runs/42")
        return [call for call in calls if call[:2] != ("issue", "list")]

    def body(self, call):
        return call[call.index("--body") + 1]

    def test_a_fresh_profile_and_a_green_run_file_nothing(self):
        self.assertEqual([], self.report())

    def test_a_stale_profile_files_one_labelled_issue_with_the_commands(self):
        [call] = self.report(warnings=[STALE])
        self.assertEqual(("issue", "create"), call[:2])
        self.assertEqual(["bug", "needs-triage"], [call[i + 1] for i, arg in enumerate(call) if arg == "--label"])
        body = self.body(call)
        self.assertIn("https://example.invalid/runs/42", body)
        self.assertIn(STALE, body)
        self.assertIn("RUN=42\n", body)
        self.assertLess(body.index("rm -rf androidApp/src/release/generated"), body.index("gh run download"))
        self.assertIn('gh run download "$RUN" -R owner/app -n baseline-profile -D androidApp/src/release/generated', body)

    def test_a_failed_run_asks_for_a_new_run(self):
        [call] = self.report(phone="failure", merge="skipped")
        body = self.body(call)
        self.assertIn("`phone` job ended as failure", body)
        self.assertNotIn("`merge` job", body)
        self.assertIn("gh workflow run android-baseline-profile.yml -R owner/app --ref edge", body)
        self.assertNotIn("RUN=42", body)

    def test_a_timed_out_job_is_reported(self):
        [call] = self.report(tv="cancelled", merge="skipped")
        self.assertIn("`tv` job ended as cancelled", self.body(call))

    def test_an_open_issue_gets_a_comment_instead_of_a_second_issue(self):
        [call] = self.report(warnings=[STALE], open_issues=[{"number": 7, "title": issue.TITLE}])
        self.assertEqual(("issue", "comment", "7"), call[:3])

    def test_an_issue_with_a_similar_title_is_not_reused(self):
        [call] = self.report(warnings=[STALE], open_issues=[{"number": 7, "title": issue.TITLE + " on TV"}])
        self.assertEqual(("issue", "create"), call[:2])


if __name__ == "__main__":
    unittest.main()
