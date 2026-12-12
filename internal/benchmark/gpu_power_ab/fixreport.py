#!/usr/bin/env python3
"""Per-variant GPU cost table for a GPU-power A/B.

usage: fixreport.py <data_dir> <invocations_root>
Reads <data_dir>/windows.jsonl (collect.py, labels "<variant>-r<round>/<method>") and each
invocation's benchmark JSON for CPU frame P50. Every invocation reduces to its iteration median
first; a variant's change is against the control of the same round, then averaged over rounds.
"""

import json
import statistics as st
import sys
from collections import Counter, defaultdict
from pathlib import Path

METRICS = ["gpu_mW", "gpuL2_mW", "wait_ms", "freq_MHz", "cpuP50_ms"]
SCALED_METRICS = {
    "rail_uW:gpu": "gpu_mW",
    "rail_uW:gpu.l2": "gpuL2_mW",
    "gpu:freq_avg_khz": "freq_MHz",
}
WAIT_SUM = "gpu:waitForever_sum_ms"
WAIT_COUNT = "gpu:waitForever_n"


def load(data, root):
    """Return iteration counts and per-metric medians by (variant, round, method)."""
    inv = defaultdict(lambda: defaultdict(list))
    counts = Counter()
    with (Path(data) / "windows.jsonl").open() as windows:
        for line in windows:
            row = json.loads(line)
            label, method = row["label"].split("/")
            variant, rnd = label.rsplit("-", 1)
            key = variant, rnd, method
            counts[key] += 1
            m = inv[key]
            w = row["window"]
            for source in (*SCALED_METRICS, WAIT_SUM, WAIT_COUNT):
                if source not in w:
                    print(f"WARNING {row['label']} iter {row['iter']}: missing {source}", file=sys.stderr)
            for source, metric in SCALED_METRICS.items():
                if source in w:
                    m[metric].append(w[source] / 1000)
            if WAIT_SUM in w and WAIT_COUNT in w:
                n = w[WAIT_COUNT]
                m["wait_ms"].append(0 if n == 0 else w[WAIT_SUM] / n)

    med = {}
    for key, samples in inv.items():
        variant, rnd, method = key
        directory = Path(root) / f"{variant}-{rnd}" / method
        report_path, = directory.rglob("*-benchmarkData.json")
        benchmark, = json.loads(report_path.read_text())["benchmarks"]
        med[key] = {metric: st.median(values) for metric, values in samples.items()}
        med[key]["iterations"] = counts[key]
        med[key]["sample_counts"] = {metric: len(values) for metric, values in samples.items()}
        cpu = benchmark.get("sampledMetrics", {}).get("frameDurationCpuMs", {})
        if "P50" in cpu:
            med[key]["cpuP50_ms"] = cpu["P50"]
    return med


def metric_cell(metric, variant, rounds, values, control, iterations, warnings):
    samples = [m[metric] for m in values.values() if metric in m]
    if not samples:
        return "n/a"
    cell = f"{st.mean(samples):.2f}"
    # CPU P50 comes from the benchmark report, not individual trace windows.
    if metric != "cpuP50_ms":
        count = sum(m["sample_counts"].get(metric, 0) for m in values.values())
        if count < iterations:
            cell += f" (n={count})"
    if variant == "ctl":
        return cell

    deltas = []
    missing = []
    for rnd in rounds:
        value = values.get(rnd, {}).get(metric)
        baseline = control.get(rnd, {}).get(metric)
        if value is not None and baseline:
            deltas.append(value / baseline - 1)
        elif rnd in values and rnd in control:
            if value is None:
                missing.append(f"{variant} {rnd}")
            if not baseline:
                missing.append(f"ctl {rnd}" + (" (zero)" if baseline == 0 else ""))
    if missing:
        warnings.append(f"WARNING {variant} {metric}: missing usable data for {', '.join(missing)}")
    if deltas:
        changes = ",".join(f"{100 * change:+.0f}" for change in deltas)
        cell += f" {100 * st.mean(deltas):+.1f}% [{changes}]"
    else:
        cell += " n/a"
    if len(deltas) != len(rounds):
        cell += f" incomplete ({len(deltas)}/{len(rounds)} pairs)"
    return cell


def report(med):
    out = []
    for method in sorted({k[2] for k in med}):
        by_variant = defaultdict(dict)
        for (variant, rnd, name), metrics in med.items():
            if name == method:
                by_variant[variant][rnd] = metrics
        rounds = sorted({rnd for values in by_variant.values() for rnd in values})
        control = by_variant.get("ctl", {})
        out.append(f"\n== {method}")
        rows = [["variant", "coverage", *METRICS]]
        warnings = []
        for variant in sorted(by_variant, key=lambda v: (v != "ctl", v)):
            values = by_variant[variant]
            missing = [rnd for rnd in rounds if rnd not in values]
            if missing:
                warnings.append(f"WARNING {variant}: missing rounds {', '.join(missing)}")
            iterations = sum(m["iterations"] for m in values.values())
            pairs = len(values.keys() & control.keys())
            coverage = f"iters={iterations} pairs={pairs}/{len(rounds)}"
            cells = [metric_cell(x, variant, rounds, values, control, iterations, warnings) for x in METRICS]
            rows.append([variant, coverage, *cells])
        if not control:
            warnings.append(f"WARNING ctl: missing rounds {', '.join(rounds)}")
        widths = [max(map(len, column)) for column in zip(*rows)]
        for row in rows:
            out.append("  ".join(cell.ljust(width) for cell, width in zip(row, widths)).rstrip())
        out.extend(warnings)
        control_gpu = [control.get(rnd, {}).get("gpu_mW") for rnd in rounds]
        if len(control_gpu) > 1 and all(control_gpu):
            powers = ", ".join(f"{x:.1f}" for x in control_gpu)
            spread = 100 * (max(control_gpu) / min(control_gpu) - 1)
            out.append(f"   A/A control gpu_mW across rounds: {powers} (spread {spread:.1f}%)")
    return "\n".join(out)


def main():
    text = report(load(sys.argv[1], sys.argv[2]))
    if text:
        print(text)


if __name__ == "__main__":
    main()
