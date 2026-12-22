import importlib.util
import json
import os
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
ISSUE_LABELS = ("bug", "needs-triage")
TITLE = "Android baseline profile needs a refresh"
WORKFLOW = "android-baseline-profile.yml"

spec = importlib.util.spec_from_file_location("check_baseline_profile", ROOT / "tools/check_baseline_profile.py")
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


def failed_jobs(needs):
    return [f"the scheduled run's `{name}` job ended as {job['result']}"
            for name, job in needs.items() if job["result"] not in ("success", "skipped")]


def issue_body(reasons, has_artifact, repository, run_id, run_url):
    lines = [run_url, "", *(f"- {reason}" for reason in reasons), ""]
    if not has_artifact:
        lines += ["This run produced no profile. Fix the failing job, then start a new run and put its id in `RUN` below:", "",
                  "```bash", f"gh workflow run {WORKFLOW} -R {repository} --ref edge", "```", ""]
    lines += ["Check in the generated profile from a worktree based on `edge`:", "",
              "```bash",
              f"RUN={run_id if has_artifact else '<run id>'}",
              "rm -rf androidApp/src/release/generated",
              f'gh run download "$RUN" -R {repository} -n baseline-profile -D androidApp/src/release/generated',
              "python3 tools/check_baseline_profile.py",
              "git add androidApp/src/release/generated",
              'git commit -m "chore: refresh the Android baseline profile"',
              "```"]
    return "\n".join(lines)


def gh(*args):
    return subprocess.run(["gh", *args], check=True, text=True, capture_output=True).stdout


def file_issue(body, repository):
    found = json.loads(gh("issue", "list", "-R", repository, "--state", "open", "--search", f'"{TITLE}" in:title',
                          "--json", "number,title"))
    existing = next((issue["number"] for issue in found if issue["title"] == TITLE), None)
    if existing:
        gh("issue", "comment", str(existing), "-R", repository, "--body", body)
    else:
        gh("issue", "create", "-R", repository, "--title", TITLE, "--body", body,
           *[arg for label in ISSUE_LABELS for arg in ("--label", label)])


def report(root, needs, repository, run_id, run_url, max_commits=checker.DEFAULT_MAX_COMMITS):
    errors, warnings, _ = checker.check(root, max_commits)
    reasons = errors + warnings + failed_jobs(needs)
    if reasons:
        file_issue(issue_body(reasons, needs["merge"]["result"] == "success", repository, run_id, run_url), repository)
    return reasons


if __name__ == "__main__":
    repository, run_id = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_RUN_ID"]
    run_url = f"{os.environ['GITHUB_SERVER_URL']}/{repository}/actions/runs/{run_id}"
    print("\n".join(report(ROOT, json.loads(os.environ["NEEDS"]), repository, run_id, run_url)) or "Nothing to report.")
