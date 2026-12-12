"""Run with: python3 -m unittest discover -s internal/benchmark -p 'test_collect.py'."""

import csv
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from gpu_power_ab.collect import parse_window


class CollectTest(unittest.TestCase):
    def collect(self, indices, memory, fail_last=False):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        directory = root / "archive_iter999_x"
        directory.mkdir()
        benchmark = {"name": "m", "metrics": {"memoryGpu": {"runs": memory}}}
        (directory / "m-benchmarkData.json").write_text(json.dumps({"benchmarks": [benchmark]}))
        for pos, i in enumerate(indices):
            (directory / f"m_iter{i:03}_{pos}.perfetto-trace").touch()
        processor = root / "processor"
        processor.write_text("""#!/bin/sh
case "$2:$3" in
  *frames.sql:*_iter001_*) if [ "$FAIL_LAST" = "True" ]; then exit 1; fi ;;
esac
echo kind,key,value
echo rail_uW,gpu,1000
""")
        processor.chmod(0o755)
        result = subprocess.run(
            [sys.executable, Path(__file__).with_name("collect.py"), root, f"ctl-r1/m={directory}"],
            env=dict(os.environ, TRACE_PROCESSOR=str(processor), FAIL_LAST=str(fail_last)),
            capture_output=True, text=True,
        )
        windows = [json.loads(line) for line in (root / "windows.jsonl").read_text().splitlines()]
        frames = list(csv.reader((root / "frames.csv").read_text().splitlines()))
        return result, windows, frames

    def test_collect_checksTraceIndicesBeforeWritingRows(self):
        for indices in ([2, 0], [0, 0], [1, 2]):
            with self.subTest(indices=indices):
                result, windows, frames = self.collect(indices, [10, 20, 30])
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("iteration indices", result.stderr)
                self.assertEqual(windows, [])
                self.assertEqual(frames, [])

        result, windows, frames = self.collect([1, 0], [10, 20])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual([(w["iter"], w["memory"]["memoryGpu"]) for w in windows], [(0, 10), (1, 20)])
        self.assertEqual([row[2] for row in frames[1:]], ["0", "1"])

    def test_collect_rejectsShortMemoryRunsBeforeWritingRows(self):
        result, windows, frames = self.collect([0, 1], [10])
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("memoryGpu", result.stderr)
        self.assertEqual(windows, [])
        self.assertEqual(frames, [])

    def test_collect_rejectsExtraMemoryRun(self):
        result, windows, frames = self.collect(range(8), list(range(9)))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("memoryGpu", result.stderr)
        self.assertEqual(windows, [])
        self.assertEqual(frames, [])

    def test_collect_discardsInvocationWhenLastFrameQueryFails(self):
        result, windows, frames = self.collect([0, 1], [10, 20], fail_last=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("frames.sql", result.stderr)
        self.assertEqual(windows, [])
        self.assertEqual(frames, [])


class ParseWindowTest(unittest.TestCase):
    def test_parse_window_dropsNullValues(self):
        rows = [
            ["kind", "key", "value"],
            ["rail_uW", "gpu", "71017.22"],
            ["gpu", "util_avg", "[NULL]"],
            ["gpu", "freq_avg_khz", "NULL"],
            ["skia", "x", ""],
            ["bad"],
        ]
        self.assertEqual(parse_window(rows), {"rail_uW:gpu": 71017.22})

    def test_parse_window_keepsZero(self):
        rows = [["kind", "key", "value"], ["gpu", "waitForever_n", "0"]]
        self.assertEqual(parse_window(rows), {"gpu:waitForever_n": 0.0})
        self.assertIsInstance(parse_window(rows)["gpu:waitForever_n"], float)


class WindowSqlTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            create table slice(ts integer, dur integer, name text, track_id integer);
            create table process(upid integer, pid integer, name text);
            create table thread(utid integer, upid integer, name text);
            create table thread_track(id integer, utid integer);
            create table counter_track(id integer, name text);
            create table counter(track_id integer, ts integer, value real);

            insert into process values (1, 1, 'dev.chrisbanes.haze.sample.android');
            insert into thread values (1, 1, 'GPU completion');
            insert into thread_track values (1, 1);
            insert into slice values
                (1000000000, 10000000000, 'measureBlock', 0),
                (2000000000, 2500000, 'waitForever', 1);
            insert into counter_track values
                (1, 'gpufreq'), (2, 'power.rails.gpu'),
                (3, 'gpu_util Frequency'), (4, 'Skia GPU Bytes');
            insert into counter values
                (2, 2000000000, 100), (2, 3000000000, 160),
                (3, 2000000000, 40), (3, 3000000000, 60),
                (4, 2000000000, 1024), (4, 3000000000, 2048);
        """)

    def window_metrics(self, samples):
        self.db.executemany(
            "insert into counter values (1, ?, ?)",
            [(seconds * 10**9, khz) for seconds, khz in samples],
        )
        sql = Path(__file__).with_name("window.sql").read_text()
        return {(kind, key): value for kind, key, value in self.db.execute(sql)}

    def test_windowSql_weightsFrequencyThroughBothBoundaries(self):
        metrics = self.window_metrics([(0, 100000), (2, 200000), (3, 300000)])
        self.assertEqual(metrics["gpu", "freq_avg_khz"], 270000)

    def test_windowSql_usesActiveFrequencyWithoutSamplesInsideWindow(self):
        metrics = self.window_metrics([(0, 100000), (12, 200000)])
        self.assertEqual(metrics["gpu", "freq_avg_khz"], 100000)

    def test_windowSql_otherMetrics(self):
        metrics = self.window_metrics([(0, 100000), (2, 200000), (3, 300000)])
        del metrics["gpu", "freq_avg_khz"]
        self.assertEqual(metrics, {
            ("rail_uW", "gpu"): 60,
            ("gpu", "waitForever_n"): 1,
            ("gpu", "waitForever_sum_ms"): 2.5,
            ("gpu", "util_avg"): 50,
            ("skia", "Skia GPU Bytes"): 2048,
            ("window", "dur_ms"): 10000,
        })


if __name__ == "__main__":
    unittest.main()
