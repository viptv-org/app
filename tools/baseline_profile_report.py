#!/usr/bin/env python3
"""Summarize Macrobenchmark startup and frame timing JSON from CI runs."""
import argparse
import json
from pathlib import Path


def collect(directory):
    results = {}
    directory = Path(directory)
    if not directory.exists():
        return results
    for path in sorted(directory.rglob("*.json")):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        if not isinstance(data, dict) or "benchmarks" not in data:
            continue
        for benchmark in data.get("benchmarks", []):
            name = f"{benchmark.get('className', '').split('.')[-1]}.{benchmark.get('name', '')}"
            entry = results.setdefault(name, {"metrics": {}, "sampled": {}})
            for metric, value in benchmark.get("metrics", {}).items():
                entry["metrics"][metric] = value
            for metric, value in benchmark.get("sampledMetrics", {}).items():
                entry["sampled"][metric] = value
    return results


def overrun_jank_pct(sampled):
    runs = sampled.get("frameOverrunMs", {}).get("runs", [])
    values = [frame for iteration in runs for frame in iteration]
    if not values:
        return None
    return 100.0 * sum(1 for frame in values if frame > 0) / len(values)


def fmt(value):
    return "" if value is None else f"{value:.2f}"


def rows(phase, results):
    output = []
    for name in sorted(results):
        entry = results[name]
        for metric, value in sorted(entry["metrics"].items()):
            output.append((name, metric, "median", fmt(value.get("median")), phase))
            output.append((name, metric, "min", fmt(value.get("minimum")), phase))
            output.append((name, metric, "max", fmt(value.get("maximum")), phase))
        for metric, value in sorted(entry["sampled"].items()):
            for stat in ("P50", "P90", "P95", "P99"):
                output.append((name, metric, stat, fmt(value.get(stat)), phase))
        jank = overrun_jank_pct(entry["sampled"])
        if jank is not None:
            output.append((name, "frameOverrunMs", "janky%", fmt(jank), phase))
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", type=Path, required=True)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--markdown", type=Path, required=True)
    parser.add_argument("--json", type=Path, required=True)
    args = parser.parse_args()
    before = collect(args.before)
    after = collect(args.after)
    before_rows = {(n, m, s): v for n, m, s, v, _ in rows("before", before)}
    after_rows = {(n, m, s): v for n, m, s, v, _ in rows("after", after)}
    keys = sorted(set(before_rows) | set(after_rows))
    lines = [
        "### Android baseline profile benchmarks (CI TV emulator)",
        "",
        "| Benchmark | Metric | Stat | Before | After | Change |",
        "|---|---|---|---:|---:|---:|",
    ]
    data = {"before": before, "after": after, "rows": []}
    for name, metric, stat in keys:
        old = before_rows.get((name, metric, stat), "")
        new = after_rows.get((name, metric, stat), "")
        change = ""
        if old and new:
            try:
                change = fmt(float(new) - float(old))
            except ValueError:
                pass
        lines.append(f"| {name} | {metric} | {stat} | {old} | {new} | {change} |")
        data["rows"].append({"benchmark": name, "metric": metric, "stat": stat, "before": old, "after": new, "change": change})
    for name in sorted(after):
        jank = overrun_jank_pct(after[name]["sampled"])
        if jank is not None:
            lines.append(f"\n{name}: frameOverrunMs > 0 on {jank:.2f}% of frames (after)")
    for name in sorted(before):
        jank = overrun_jank_pct(before[name]["sampled"])
        if jank is not None:
            lines.append(f"{name}: frameOverrunMs > 0 on {jank:.2f}% of frames (before)")
    text = "\n".join(lines) + "\n"
    args.markdown.write_text(text, encoding="utf-8")
    args.json.write_text(json.dumps(data, indent=2), encoding="utf-8")
    print(text)


if __name__ == "__main__":
    main()
