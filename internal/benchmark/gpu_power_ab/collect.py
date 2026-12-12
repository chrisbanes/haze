#!/usr/bin/env python3
"""Run window.sql and frames.sql over every trace of the given invocations.

usage: [TRACE_PROCESSOR=<path>] collect.py <out_dir> <label>=<invocation_dir> ...
TRACE_PROCESSOR names the trace processor binary (default: trace_processor_shell on PATH).
Appends to <out_dir>/windows.jsonl (one row per iteration) and <out_dir>/frames.csv (one row per
frame). The iteration index matches the benchmark JSON run index (trace iterNNN).
"""

import csv
import glob
import io
import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def trace_processor():
    return os.environ.get("TRACE_PROCESSOR", "trace_processor_shell")


def q(sql, trace):
    out = subprocess.run(
        [trace_processor(), "-q", os.path.join(HERE, sql), trace],
        capture_output=True,
        text=True,
        check=True,
    ).stdout
    return list(csv.reader(io.StringIO(out)))


def parse_window(rows):
    return {
        f"{r[0]}:{r[1]}": float(r[2])
        for r in rows[1:]
        if len(r) == 3 and r[2] not in ("", "NULL", "[NULL]")
    }


def collect_invocation(label, d, include_header):
    """Buffer both outputs until all trace queries for this invocation succeed."""
    js = glob.glob(f"{d}/**/*-benchmarkData.json", recursive=True)
    if len(js) != 1:
        raise ValueError(f"{label}: expected one device JSON report, found {len(js)}")
    with open(js[0]) as report:
        b, = json.load(report)["benchmarks"]
    method = b["name"]
    mem = {k: v["runs"] for k, v in b["metrics"].items() if k.startswith("memory")}
    traces = []
    for trace in glob.glob(f"{d}/**/*.perfetto-trace", recursive=True):
        match = re.search(r"_iter(\d+)_", os.path.basename(trace))
        if not match:
            raise ValueError(f"Missing iteration index in trace: {trace}")
        traces.append((int(match.group(1)), trace))
    traces.sort()
    indices = [i for i, _ in traces]
    if not traces or indices != list(range(len(traces))):
        raise ValueError(f"{label}: expected consecutive iteration indices from 0, got {indices}")
    for name, runs in mem.items():
        if len(runs) != len(traces):
            raise ValueError(f"{label}: {name} has {len(runs)} runs for {len(traces)} traces")

    windows = []
    frames = []
    for i, trace in traces:
        window = parse_window(q("window.sql", trace))
        windows.append(json.dumps({
            "label": label,
            "method": method,
            "iter": i,
            "window": window,
            "memory": {k: v[i] for k, v in mem.items()},
        }) + "\n")
        header, *rows = q("frames.sql", trace)
        if include_header and i == 0:
            frames.append(["label", "method", "iter"] + header)
        frames.extend([label, method, i] + row for row in rows)
    return method, windows, frames


def main():
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    windows_path = os.path.join(out_dir, "windows.jsonl")
    frames_path = os.path.join(out_dir, "frames.csv")
    with open(windows_path, "a") as wf, open(frames_path, "a", newline="") as ff:
        writer = csv.writer(ff)
        for arg in sys.argv[2:]:
            label, directory = arg.split("=", 1)
            method, windows, frames = collect_invocation(label, directory, include_header=ff.tell() == 0)
            wf.writelines(windows)
            writer.writerows(frames)
            print(label, method, flush=True)


if __name__ == "__main__":
    main()
