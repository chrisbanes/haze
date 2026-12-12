#!/usr/bin/env python3
"""Verify an adb pull of one Glass A/B invocation before publishing or resuming it."""

import sys
from pathlib import Path

# ab.sh runs this script in isolated mode. Import only from the benchmark tooling directory.
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from archive_result import verify_benchmark

ITERATIONS = 8


def verify(directory: Path, method: str) -> None:
    reports = list(directory.rglob("*-benchmarkData.json"))
    if len(reports) != 1:
        raise ValueError(f"Expected one device JSON report, found {len(reports)}")
    benchmark, referenced = verify_benchmark(reports[0], method, ITERATIONS)
    sampled = benchmark["sampledMetrics"]
    if "frameDurationCpuMs" not in sampled:
        raise ValueError("Missing frameDurationCpuMs")
    for name, metric in sampled.items():
        runs = metric["runs"]
        if len(runs) != ITERATIONS or not all(isinstance(run, list) and run for run in runs):
            raise ValueError(f"Expected {ITERATIONS} non-empty runs for {name}")

    # collect.py reads every trace in the directory. Match that set to the verified references.
    traces = list(directory.rglob("*.perfetto-trace"))
    if (len(traces) != ITERATIONS or len(referenced) != ITERATIONS
            or referenced != {t.resolve() for t in traces}):
        raise ValueError(f"Expected exactly {ITERATIONS} distinct referenced Perfetto traces")
    print("verified", method, {k: v["runs"] for k, v in benchmark["metrics"].items() if "Count" in k})


if __name__ == "__main__":
    try:
        verify(Path(sys.argv[1]), sys.argv[2])
    except (OSError, ValueError, KeyError, TypeError) as error:
        sys.exit(f"Verification failed for {sys.argv[1]}: {error}")
