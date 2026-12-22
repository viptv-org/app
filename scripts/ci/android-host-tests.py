import argparse
import os
from pathlib import Path
import xml.etree.ElementTree as ET


def counts(directory):
    total = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0, "seconds": 0.0, "classes": 0}
    for path in sorted(Path(directory).glob("TEST-*.xml")):
        suite = ET.parse(path).getroot()
        total["classes"] += 1
        for name in ("tests", "failures", "errors", "skipped"):
            total[name] += int(suite.get(name, 0))
        total["seconds"] += float(suite.get("time", 0))
    return total


def duration(seconds):
    minutes, rest = divmod(round(float(seconds)), 60)
    return f"{minutes}m {rest}s" if minutes else f"{rest}s"


def summary(total, directory, job_seconds=None):
    if total["tests"] == 0:
        return (f"## Android host tests\n\nThe host test task ran no test: no result XML under `{directory}`.\n", False)
    lines = [
        "## Android host tests",
        "",
        "| Tests | Classes | Failed | Skipped | Test time | Job time |",
        "| ---: | ---: | ---: | ---: | ---: | ---: |",
        f"| {total['tests']} | {total['classes']} | {total['failures'] + total['errors']} | {total['skipped']} | "
        f"{duration(total['seconds'])} | {duration(job_seconds) if job_seconds else 'not measured'} |",
    ]
    return "\n".join(lines) + "\n", True


def write(text):
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as stream:
            stream.write(text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("summary",))
    parser.add_argument("--results", type=Path, required=True)
    args = parser.parse_args()
    text, ran = summary(counts(args.results), args.results,
                        os.environ.get("HOST_TEST_SECONDS") or None)
    write(text)
    if not ran:
        raise SystemExit(1)