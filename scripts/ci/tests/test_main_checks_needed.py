import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location('main_checks', ROOT / 'scripts/ci/main-checks-needed.py')
main_checks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(main_checks)

SHA = 'abc123'
CHECKS_JOB = {'name': main_checks.CHECKS_JOB, 'conclusion': 'success'}
SIMULATOR_JOB = {'name': main_checks.SIMULATOR_JOB, 'conclusion': 'success'}


def edge_run(run_id, workflow, **overrides):
    run = {
        'id': run_id, 'workflow': workflow, 'event': 'push', 'head_branch': 'edge',
        'head_sha': SHA, 'conclusion': 'success',
    }
    run.update(overrides)
    return run


class FakeGitHub:
    def __init__(self, runs=(), jobs=None, error=None, job_error=None):
        self.runs, self.job_lists = list(runs), jobs or {}
        self.error, self.job_error = error, job_error

    def commit_runs(self, workflow, sha):
        if self.error:
            raise OSError(self.error)
        return [run for run in self.runs if run['workflow'] == workflow and run['head_sha'] == sha]

    def jobs(self, run_id):
        if self.job_error:
            raise OSError(self.job_error)
        return self.job_lists.get(run_id, [])


def covered_github():
    return FakeGitHub(
        [edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
        {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]})


class DecideTest(unittest.TestCase):
    def test_a_commit_with_successful_edge_app_checks_and_simulator_runs_needs_no_runner(self):
        needed, reason = main_checks.decide(covered_github(), SHA)
        self.assertFalse(needed)
        self.assertIn('already passed on edge', reason)

    def test_a_missing_or_unsuccessful_app_checks_run_needs_the_full_checks(self):
        cases = {
            'no run': ([edge_run(2, main_checks.IOS_SIMULATOR)], {2: [SIMULATOR_JOB]}),
            'failed run': ([edge_run(1, main_checks.APP_CHECKS, conclusion='failure'), edge_run(2, main_checks.IOS_SIMULATOR)],
                           {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
            'failed checks job': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
                                  {1: [{'name': main_checks.CHECKS_JOB, 'conclusion': 'failure'}], 2: [SIMULATOR_JOB]}),
            'skipped checks job': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
                                   {1: [{'name': main_checks.CHECKS_JOB, 'conclusion': 'skipped'}], 2: [SIMULATOR_JOB]}),
            'no checks job': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
                              {1: [], 2: [SIMULATOR_JOB]}),
            'pull request run': ([edge_run(1, main_checks.APP_CHECKS, event='pull_request'), edge_run(2, main_checks.IOS_SIMULATOR)],
                                 {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
            'another branch': ([edge_run(1, main_checks.APP_CHECKS, head_branch='main'), edge_run(2, main_checks.IOS_SIMULATOR)],
                               {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
            'another commit': ([edge_run(1, main_checks.APP_CHECKS, head_sha='other'), edge_run(2, main_checks.IOS_SIMULATOR)],
                               {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
        }
        for name, (runs, jobs) in cases.items():
            with self.subTest(name):
                needed, reason = main_checks.decide(FakeGitHub(runs, jobs), SHA)
                self.assertTrue(needed)
                self.assertIn('app checks', reason)

    def test_a_missing_or_unsuccessful_simulator_run_needs_the_full_checks(self):
        cases = {
            'no run': ([edge_run(1, main_checks.APP_CHECKS)], {1: [CHECKS_JOB]}),
            'failed run': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR, conclusion='cancelled')],
                           {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
            'plan only': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
                          {1: [CHECKS_JOB], 2: []}),
            'skipped simulator job': ([edge_run(1, main_checks.APP_CHECKS), edge_run(2, main_checks.IOS_SIMULATOR)],
                                      {1: [CHECKS_JOB], 2: [{'name': main_checks.SIMULATOR_JOB, 'conclusion': 'skipped'}]}),
            'pull request run': ([edge_run(1, main_checks.APP_CHECKS),
                                  edge_run(2, main_checks.IOS_SIMULATOR, event='pull_request')],
                                 {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
            'another branch': ([edge_run(1, main_checks.APP_CHECKS),
                                edge_run(2, main_checks.IOS_SIMULATOR, head_branch='main')],
                               {1: [CHECKS_JOB], 2: [SIMULATOR_JOB]}),
        }
        for name, (runs, jobs) in cases.items():
            with self.subTest(name):
                needed, reason = main_checks.decide(FakeGitHub(runs, jobs), SHA)
                self.assertTrue(needed)
                self.assertIn('iOS simulator', reason)

    def test_a_lookup_failure_runs_the_full_checks(self):
        for github in (FakeGitHub(error='HTTP 502'), FakeGitHub(runs=[edge_run(1, main_checks.APP_CHECKS)], job_error='HTTP 500')):
            with self.subTest(github=github):
                needed, reason = main_checks.decide(github, SHA)
                self.assertTrue(needed)
                self.assertIn('cannot read', reason)


class CommandTest(unittest.TestCase):
    def run_main(self, github, *arguments):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        out = Path(directory.name) / 'output.txt'
        stdout = io.StringIO()
        with mock.patch.object(main_checks, 'GitHub', lambda repo: github), \
                mock.patch.object(sys, 'argv', ['main-checks-needed.py', '--repo', 'viptv-org/app', '--sha', SHA,
                                                '--out', str(out)]), mock.patch.object(sys, 'stdout', stdout):
            main_checks.main()
        return out.read_text(), stdout.getvalue()

    def test_the_decision_is_written_to_the_github_output(self):
        written, stdout = self.run_main(covered_github())
        self.assertEqual('run=false\n', written)
        self.assertIn('main uses the edge results', stdout)

    def test_an_api_failure_writes_run_true(self):
        written, stdout = self.run_main(FakeGitHub(error='HTTP 502'))
        self.assertEqual('run=true\n', written)
        self.assertIn('main runs the full checks', stdout)


if __name__ == '__main__':
    unittest.main()
