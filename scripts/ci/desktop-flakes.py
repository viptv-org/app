import argparse
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ISSUE_LABELS = ("bug", "needs-triage")
TITLE_PREFIX = "Flaky desktop test: "


def flakes_in(directory):
    found = {}
    for path in sorted(Path(directory).rglob("TEST-*.xml")):
        for case in ET.parse(path).getroot().iter("testcase"):
            reruns = [child for child in case if child.tag in ("flakyFailure", "flakyError")]
            if reruns and case.find("failure") is None and case.find("error") is None:
                name = f"{case.get('classname')}.{case.get('name')}"
                message = (reruns[0].get("message") or reruns[0].get("type") or "").strip().splitlines()
                found[name] = {"retries": len(reruns), "message": message[0][:300] if message else ""}
    return dict(sorted(found.items()))


def failed(case):
    return case.find("failure") is not None or case.find("error") is not None


def failed_tests(directory):
    selectors = []
    for path in sorted(Path(directory).glob("TEST-*.xml")):
        for case in ET.parse(path).getroot().iter("testcase"):
            if failed(case):
                # Gradle selects a method, never one of its cases.
                selectors.append(f"{case.get('classname')}.{case.get('name').split('[')[0]}")
    return list(dict.fromkeys(selectors))


def merge_rerun(first, rerun, output):
    passed = set()
    for path in Path(rerun).glob("TEST-*.xml"):
        for case in ET.parse(path).getroot().iter("testcase"):
            if not failed(case) and case.find("skipped") is None:
                passed.add((case.get("classname"), case.get("name")))
    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)
    for path in sorted(Path(first).glob("TEST-*.xml")):
        tree = ET.parse(path)
        suite = tree.getroot()
        for case in suite.iter("testcase"):
            if failed(case) and (case.get("classname"), case.get("name")) in passed:
                for child in case:
                    if child.tag in ("failure", "error"):
                        child.tag = "flakyFailure" if child.tag == "failure" else "flakyError"
                        key = "failures" if child.tag == "flakyFailure" else "errors"
                        suite.set(key, str(int(suite.get(key, "1")) - 1))
        tree.write(output / path.name, encoding="unicode")


def guardrail_reports(directory):
    reports = {}
    for kind in ("timeouts", "leaks", "crashes"):
        folder = Path(directory) / kind
        reports[kind] = sorted(path.stem for path in folder.rglob("*.txt")) if folder.is_dir() else []
    return reports


def summary(flakes, reports, heading):
    lines = [f"## {heading}", ""]
    if flakes:
        lines += ["Passed only after a retry; each is counted as a flake, not a pass:", "",
                  "| Test | Retries | First failure |", "| --- | ---: | --- |"]
        lines += [f"| `{name}` | {info['retries']} | {info['message'].replace('|', '/')} |" for name, info in flakes.items()]
    else:
        lines.append("No test needed a retry.")
    for kind, title in (("timeouts", "Timed out (thread dump in the guardrail report)"),
                        ("leaks", "Left ApplicationController coroutines running"),
                        ("crashes", "Threw uncaught exceptions")):
        if reports.get(kind):
            lines += ["", f"{title}:", ""] + [f"- `{name}`" for name in reports[kind]]
    return "\n".join(lines) + "\n"


def write_summary(text):
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as stream:
            stream.write(text)


def gh(*args):
    return subprocess.run(["gh", *args], check=True, text=True, capture_output=True).stdout


def file_issues(flakes, repository, run_url):
    for name, info in flakes.items():
        title = TITLE_PREFIX + name
        found = json.loads(gh("issue", "list", "-R", repository, "--state", "open", "--search", f'"{title}" in:title',
                              "--json", "number,title"))
        existing = next((issue["number"] for issue in found if issue["title"] == title), None)
        body = f"Passed after {info['retries']} retry in {run_url}\n\nFirst failure: `{info['message']}`"
        if existing:
            gh("issue", "comment", str(existing), "-R", repository, "--body", body)
        else:
            gh("issue", "create", "-R", repository, "--title", title, "--body",
               body + "\n\nCI retries a failed desktop test once; this one failed and then passed. Fix the race, then close this issue.",
               *[arg for label in ISSUE_LABELS for arg in ("--label", label)])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("summary", "file-issues", "failed", "merge"))
    parser.add_argument("--results", type=Path, required=True)
    parser.add_argument("--first", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--reports", type=Path)
    parser.add_argument("--heading", default="Desktop test flakes")
    args = parser.parse_args()
    if args.action == "failed":
        print("\n".join(failed_tests(args.results)))
        raise SystemExit(0)
    if args.action == "merge":
        merge_rerun(args.first, args.results, args.output)
        raise SystemExit(0)
    flakes = flakes_in(args.results)
    if args.action == "summary":
        write_summary(summary(flakes, guardrail_reports(args.reports) if args.reports else {}, args.heading))
    else:
        run_url = f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}"
        file_issues(flakes, os.environ["GITHUB_REPOSITORY"], run_url)
