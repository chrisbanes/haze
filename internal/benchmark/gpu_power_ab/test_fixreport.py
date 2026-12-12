"""Run with: python3 -m unittest discover -s internal/benchmark -p 'test_fixreport.py'."""

import io
import json
import os
import tempfile
import unittest
from collections import Counter
from pathlib import Path
from unittest.mock import patch

from gpu_power_ab.fixreport import load, report


def write_fixture(tmp, rows):
    """rows: (label, window) pairs; writes windows.jsonl and one benchmark JSON per invocation."""
    data = os.path.join(tmp, "data")
    root = os.path.join(tmp, "root")
    os.makedirs(data)
    with open(os.path.join(data, "windows.jsonl"), "w") as f:
        counts = Counter()
        for label, window in rows:
            f.write(json.dumps({"label": label, "iter": counts[label], "window": window}) + "\n")
            counts[label] += 1
    bench = {"benchmarks": [{"sampledMetrics": {"frameDurationCpuMs": {"P50": 2.0}}}]}
    for label in {label for label, _ in rows}:
        inv = os.path.join(root, label)
        os.makedirs(inv)
        with open(os.path.join(inv, "x-benchmarkData.json"), "w") as f:
            json.dump(bench, f)
    return data, root


def write_rounds(tmp, rows):
    """Expand one representative window per invocation into a full eight-iteration run."""
    return write_fixture(tmp, rows * 8)


class FixReportTest(unittest.TestCase):
    def setUp(self):
        capture = patch("sys.stderr", new_callable=io.StringIO)
        self.errors = capture.start()
        self.addCleanup(capture.stop)

    def test_load_keepsOtherMetricsWithoutGpuRail(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_fixture(
                tmp,
                [
                    ("ctl-r1/lazyContainerScroll", {"rail_uW:gpu": 100000.0}),
                    ("ctl-r1/lazyContainerScroll", {"gpu:freq_avg_khz": 1.0}),
                ],
            )
            med = load(data, root)
        self.assertEqual(med[("ctl", "r1", "lazyContainerScroll")]["gpu_mW"], 100.0)
        self.assertEqual(med[("ctl", "r1", "lazyContainerScroll")]["freq_MHz"], 0.001)
        self.assertIn("WARNING ctl-r1/lazyContainerScroll iter 1: missing rail_uW:gpu\n", self.errors.getvalue())

    def test_load_usesOnlyPresentSamples(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_fixture(tmp, [
                ("ctl-r1/m", {"rail_uW:gpu": 0, "gpu:waitForever_sum_ms": 6, "gpu:waitForever_n": 2}),
                ("ctl-r1/m", {"rail_uW:gpu": 1000, "gpu:waitForever_n": 3, "rail_uW:gpu.l2": 8000}),
                ("ctl-r1/m", {"rail_uW:gpu": 2000, "gpu:waitForever_sum_ms": 10, "gpu:freq_avg_khz": 200000}),
                ("ctl-r1/m", {"rail_uW:gpu": 3000, "gpu:waitForever_n": 0, "gpu:waitForever_sum_ms": 0}),
            ])
            values = load(data, root)["ctl", "r1", "m"]
        self.assertEqual(values["gpu_mW"], 1.5)
        self.assertEqual(values["gpuL2_mW"], 8)
        self.assertEqual(values["freq_MHz"], 200)
        self.assertEqual(values["wait_ms"], 1.5)
        self.assertIn("ctl-r1/m iter 1: missing gpu:waitForever_sum_ms", self.errors.getvalue())
        self.assertIn("ctl-r1/m iter 2: missing gpu:waitForever_n", self.errors.getvalue())

    def test_report_warnsForEveryMissingFrequencyAndShowsSampleCount(self):
        window = {"rail_uW:gpu": 100000, "rail_uW:gpu.l2": 1000,
                  "gpu:waitForever_n": 1, "gpu:waitForever_sum_ms": 1}
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_fixture(tmp, [
                *[("ctl-r1/m", {**window, "gpu:freq_avg_khz": 200000})] * 8,
                ("v-r1/m", {**window, "gpu:freq_avg_khz": 100000}),
                *[("v-r1/m", window)] * 7,
            ])
            text = report(load(data, root))
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertIn("iters=8 pairs=1/1", row)
        self.assertIn("100.00 (n=1) -50.0%", row)
        self.assertEqual(row.count("(n="), 1)
        self.assertEqual(self.errors.getvalue().splitlines(), [
            f"WARNING v-r1/m iter {i}: missing gpu:freq_avg_khz" for i in range(1, 8)
        ])

    def test_report_flagsDuplicateAndPartialRoundsOnEitherSide(self):
        window = {"rail_uW:gpu": 100000, "rail_uW:gpu.l2": 1000, "gpu:freq_avg_khz": 200000,
                  "gpu:waitForever_n": 1, "gpu:waitForever_sum_ms": 1}
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", window), ("v-r1/m", window),
                ("ctl-r2/m", window), ("v-r2/m", window),
                ("ctl-r3/m", window), ("v-r3/m", window),
            ])
            path = Path(data) / "windows.jsonl"
            rows = [json.loads(line) for line in path.read_text().splitlines()]
            with path.open("w") as f:
                for row in rows:
                    if row["label"] == "v-r2/m" and row["iter"] >= 3:
                        continue
                    if row["label"] == "ctl-r1/m" and row["iter"] == 7:
                        row["iter"] = 6  # Eight windows but a duplicate index.
                    f.write(json.dumps(row) + "\n")
            text = report(load(data, root))
        for label in ("ctl-r1/m", "v-r2/m"):
            self.assertIn(f"WARNING {label}: incomplete", self.errors.getvalue())
        self.assertRegex(text, r"WARNING ctl: incomplete.*r1")
        self.assertRegex(text, r"WARNING v: incomplete.*r2")
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertIn("iters=19 pairs=1/3", row)
        self.assertIn("incomplete (1/3 pairs)", row)
        self.assertNotIn("A/A control", text)

    def test_report_warnsAndCountsMissingCpuP50ByRound(self):
        window = {"rail_uW:gpu": 100000}
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", window), ("v-r1/m", window),
                ("ctl-r2/m", window), ("v-r2/m", window),
            ])
            for label in ("ctl-r2/m", "v-r2/m"):
                path = Path(root) / label / "x-benchmarkData.json"
                path.write_text(json.dumps({"benchmarks": [{"sampledMetrics": {"frameDurationCpuMs": {}}}]}))
            text = report(load(data, root))
        for variant in ("ctl", "v"):
            self.assertIn(f"WARNING {variant}-r2/m: missing frameDurationCpuMs P50", self.errors.getvalue())
            row = next(line for line in text.splitlines() if line.startswith(variant + " "))
            self.assertIn("2.00 (n=1)", row)

    def test_report_zeroWaitCountMeansNoWait(self):
        window = {"rail_uW:gpu": 100000, "rail_uW:gpu.l2": 1000, "gpu:freq_avg_khz": 200000}
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", {**window, "gpu:waitForever_n": 2, "gpu:waitForever_sum_ms": 4}),
                ("v-r1/m", {**window, "gpu:waitForever_n": 0, "gpu:waitForever_sum_ms": 0}),
            ])
            text = report(load(data, root))
        self.assertIn("  0.00 -100.0% [-100]", text)
        self.assertEqual(self.errors.getvalue(), "")

    def test_report_missingTelemetryIsNotAnImprovement(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", {"rail_uW:gpu": 100000, "gpu:freq_avg_khz": 200000,
                              "rail_uW:gpu.l2": 8000, "gpu:waitForever_n": 2, "gpu:waitForever_sum_ms": 1}),
                ("v-r1/m", {"rail_uW:gpu": 100000}),
            ])
            text = report(load(data, root))
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertEqual(row.count("n/a"), 3)
        self.assertIn("v-r1/m iter 0: missing rail_uW:gpu.l2", self.errors.getvalue())
        self.assertNotIn("-100", row)
        self.assertIn("iters=8 pairs=1/1", row)

    def test_report_flagsMissingRailRoundAndKeepsFrequency(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", {"rail_uW:gpu": 100000}),
                ("ctl-r2/m", {"rail_uW:gpu": 100000}),
                ("v-r1/m", {"rail_uW:gpu": 110000}),
                ("v-r2/m", {"gpu:freq_avg_khz": 150000}),
            ])
            text = report(load(data, root))
        self.assertIn("v-r2/m", self.errors.getvalue())
        self.assertRegex(text, r"WARNING.*gpu_mW.*v.*r2")
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertIn("iters=16", row)
        self.assertIn("+10.0% [+10] incomplete (1/2 pairs)", row)
        self.assertIn("150.00", row)

    def test_report_flagsMissingVariantAndControlRounds(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", {"rail_uW:gpu": 100000}),
                ("v-r1/m", {"rail_uW:gpu": 120000}),
                ("ctl-r2/m", {"rail_uW:gpu": 100000}),
                ("v-r3/m", {"rail_uW:gpu": 100000}),
            ])
            text = report(load(data, root))
        self.assertRegex(text, r"WARNING.*v.*r2")
        self.assertRegex(text, r"WARNING.*ctl.*r3")
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertIn("iters=16 pairs=1/3", row)
        self.assertIn("+20.0% [+20] incomplete", row)

    def test_report_zeroControlHasNoPercentageOrSpread(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(tmp, [
                ("ctl-r1/m", {"rail_uW:gpu": 0}),
                ("ctl-r2/m", {"rail_uW:gpu": 100000}),
                ("v-r1/m", {"rail_uW:gpu": 100000}),
                ("v-r2/m", {"rail_uW:gpu": 90000}),
            ])
            text = report(load(data, root))
        self.assertIn("-10.0% [-10] incomplete (1/2 pairs)", text)
        self.assertNotIn("A/A control", text)

    def test_report_deltaAgainstSameRoundControl(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(
                tmp,
                [
                    ("ctl-r1/m", {"rail_uW:gpu": 100000.0}),
                    ("v-r1/m", {"rail_uW:gpu": 110000.0}),
                    ("ctl-r2/m", {"rail_uW:gpu": 200000.0}),
                    ("v-r2/m", {"rail_uW:gpu": 180000.0}),
                ],
            )
            text = report(load(data, root))
        row = next(line for line in text.splitlines() if line.startswith("v "))
        self.assertIn("+0.0% [+10,-10]", row)
        self.assertIn("A/A control gpu_mW across rounds: 100.0, 200.0 (spread 100.0%)", text)

    def test_report_skipsVariantWithoutMethodData(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_rounds(
                tmp,
                [
                    ("ctl-r1/a", {"rail_uW:gpu": 100000.0}),
                    ("w-r1/a", {"rail_uW:gpu": 110000.0}),
                    ("ctl-r1/b", {"rail_uW:gpu": 100000.0}),
                ],
            )
            text = report(load(data, root))
        section_b = text.split("== b")[1]
        self.assertNotIn("w ", section_b)
        self.assertIn("ctl", section_b)


if __name__ == "__main__":
    unittest.main()
