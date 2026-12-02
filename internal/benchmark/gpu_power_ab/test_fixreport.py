"""Run with: python3 -m unittest discover -s internal/benchmark -p 'test_fixreport.py'."""

import json
import os
import tempfile
import unittest

from gpu_power_ab.fixreport import load, report


def write_fixture(tmp, rows):
    """rows: (label, window) pairs; writes windows.jsonl and one benchmark JSON per invocation."""
    data = os.path.join(tmp, "data")
    root = os.path.join(tmp, "root")
    os.makedirs(data)
    with open(os.path.join(data, "windows.jsonl"), "w") as f:
        for label, window in rows:
            f.write(json.dumps({"label": label, "window": window}) + "\n")
    bench = {"benchmarks": [{"sampledMetrics": {"frameDurationCpuMs": {"P50": 2.0}}}]}
    for label in {label for label, _ in rows}:
        inv = os.path.join(root, label)
        os.makedirs(inv)
        with open(os.path.join(inv, "x-benchmarkData.json"), "w") as f:
            json.dump(bench, f)
    return data, root


class FixReportTest(unittest.TestCase):
    def test_load_skipsIterationsWithoutGpuRail(self):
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

    def test_report_deltaAgainstSameRoundControl(self):
        with tempfile.TemporaryDirectory() as tmp:
            data, root = write_fixture(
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
            data, root = write_fixture(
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
