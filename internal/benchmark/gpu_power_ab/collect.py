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


def main():
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    wf = open(os.path.join(out_dir, "windows.jsonl"), "a")
    ff_path = os.path.join(out_dir, "frames.csv")
    new_csv = not os.path.exists(ff_path)
    ff = csv.writer(open(ff_path, "a", newline=""))
    for arg in sys.argv[2:]:
        label, d = arg.split("=", 1)
        js = glob.glob(f"{d}/**/*benchmarkData.json", recursive=True)
        assert len(js) == 1, (d, js)
        b = json.load(open(js[0]))["benchmarks"][0]
        method = b["name"]
        mem = {k: v["runs"] for k, v in b["metrics"].items() if k.startswith("memory")}
        traces = []
        for trace in glob.glob(f"{d}/**/*.perfetto-trace", recursive=True):
            match = re.search(r"_iter(\d+)_", os.path.basename(trace))
            if not match:
                raise ValueError(f"Missing iteration index in trace: {trace}")
            traces.append((int(match.group(1)), trace))
        for i, t in sorted(traces):
            win = parse_window(q("window.sql", t))
            wf.write(
                json.dumps(
                    {
                        "label": label,
                        "method": method,
                        "iter": i,
                        "window": win,
                        "memory": {k: v[i] for k, v in mem.items() if i < len(v)},
                    }
                )
                + "\n"
            )
            rows = q("frames.sql", t)
            if new_csv:
                ff.writerow(["label", "method", "iter"] + rows[0])
                new_csv = False
            for r in rows[1:]:
                ff.writerow([label, method, i] + r)
        print(label, method, flush=True)


if __name__ == "__main__":
    main()
