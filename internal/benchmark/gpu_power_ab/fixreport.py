#!/usr/bin/env python3
"""Per-variant GPU cost table for a GPU-power A/B.

usage: fixreport.py <data_dir> <invocations_root>
Reads <data_dir>/windows.jsonl (collect.py, labels "<variant>-r<round>/<method>") and each
invocation's benchmark JSON for CPU frame P50. Every invocation reduces to its iteration median
first; a variant's change is against the control of the same round, then averaged over rounds.
"""

import glob
import json
import statistics as st
import sys
from collections import defaultdict

METRICS = ["gpu_mW", "gpuL2_mW", "wait_ms", "freq_MHz", "cpuP50_ms"]


def load(data, root):
    """Return {(variant, round, method): {metric: median over iterations}}."""
    inv = defaultdict(lambda: defaultdict(list))
    for line in open(f"{data}/windows.jsonl"):
        r = json.loads(line)
        label, method = r["label"].split("/")
        variant, rnd = label.rsplit("-", 1)
        w = r["window"]
        if "rail_uW:gpu" not in w:
            continue  # The rail counters can miss a short window; the iteration has no power to report.
        n = max(w.get("gpu:waitForever_n", 0), 1)
        m = inv[(variant, rnd, method)]
        m["gpu_mW"].append(w["rail_uW:gpu"] / 1000)
        m["gpuL2_mW"].append(w.get("rail_uW:gpu.l2", 0) / 1000)
        m["wait_ms"].append(w.get("gpu:waitForever_sum_ms", 0) / n)
        m["freq_MHz"].append(w.get("gpu:freq_avg_khz", 0) / 1000)
    for (variant, rnd, method), m in inv.items():
        js = glob.glob(f"{root}/{variant}-{rnd}/{method}/**/*benchmarkData.json", recursive=True)
        b = json.load(open(js[0]))["benchmarks"][0]
        m["cpuP50_ms"] = [b["sampledMetrics"]["frameDurationCpuMs"]["P50"]]
    return {k: {mk: st.median(v) for mk, v in m.items()} for k, m in inv.items()}


def report(med):
    variants = sorted({k[0] for k in med}, key=lambda v: (v != "ctl", v))
    rounds = sorted({k[1] for k in med})
    methods = sorted({k[2] for k in med})
    out = []
    for method in methods:
        out.append(f"\n== {method}")
        out.append(f"{'variant':8}" + "".join(f"{x:>22}" for x in METRICS))
        for v in variants:
            if not any((v, r, method) in med for r in rounds):
                continue  # No data for this method; st.mean of nothing would raise.
            cells = []
            for x in METRICS:
                vals = [med[(v, r, method)][x] for r in rounds if (v, r, method) in med]
                deltas = [
                    med[(v, r, method)][x] / med[("ctl", r, method)][x] - 1
                    for r in rounds
                    if (v, r, method) in med and ("ctl", r, method) in med and med[("ctl", r, method)][x]
                ]
                d = "" if v == "ctl" or not deltas else f" {100 * st.mean(deltas):+5.1f}% [{','.join(f'{100 * y:+.0f}' for y in deltas)}]"
                cells.append(f"{st.mean(vals):8.2f}{d}")
            out.append(f"{v:8}" + "".join(f"{c:>22}" for c in cells))
        if all(("ctl", r, method) in med for r in rounds) and len(rounds) > 1:
            a = [med[("ctl", r, method)]["gpu_mW"] for r in rounds]
            out.append(f"   A/A control gpu_mW across rounds: {', '.join(f'{x:.1f}' for x in a)} (spread {100 * (max(a) / min(a) - 1):.1f}%)")
    return "\n".join(out)


def main():
    text = report(load(sys.argv[1], sys.argv[2]))
    if text:
        print(text)


if __name__ == "__main__":
    main()
