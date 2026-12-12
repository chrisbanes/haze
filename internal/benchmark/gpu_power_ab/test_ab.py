"""Run with: python3 -m unittest discover -s internal/benchmark -p 'test_ab.py'."""

import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path


FAKE_ADB = """#!/bin/bash
set -eu
echo "$*" >> "$CALLS"
case "$*" in
  "shell pidof "*) exit 1 ;;
  "shell dumpsys battery")
    echo "temperature: $TEMPERATURE"
    exit "$BATTERY_STATUS" ;;
  "shell dumpsys window")
    echo "isKeyguardShowing=$LOCKED"
    # Force a broken pipe if the reader stops at the first line.
    if [ "$LOCKED" = true ]; then
      yes padding | head -n 100000
    fi
    exit "$WINDOW_STATUS" ;;
  "shell dumpsys thermalservice") echo "Thermal Status: 0"; exit "${THERMAL_STATUS:-0}" ;;
  "shell am instrument "*) echo "OK (1 test)" ;;
  "pull "*)
    cp -R "$FIXTURE" "$3/"
    exit "$PULL_STATUS" ;;
esac
"""


class AbTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.out = root / "out"
        self.dest = self.out / "ctl-r1" / "sample"
        self.schedule = root / "schedule"
        self.schedule.write_text("ctl-r1 ctl sample\n")
        self.calls = root / "calls"
        self.calls.touch()
        (root / "ctl").mkdir()
        (root / "ctl/android-benchmarkRelease.apk").touch()
        bench = root / "benchmark.apk"
        bench.touch()
        for name, script in (("adb", FAKE_ADB), ("sleep", "#!/bin/sh\nexit 0\n")):
            (root / name).write_text(script)
            (root / name).chmod(0o755)
        self.fixture = root / "additional_test_output"
        self.fixture.mkdir()
        self.benchmark = {
            "className": "dev.chrisbanes.haze.GlassProfilingBenchmark",
            "name": "sample",
            "repeatIterations": 8,
            "metrics": {"frameCount": {"runs": [180] * 8}, "memoryGpu": {"runs": [42] * 8}},
            "sampledMetrics": {"frameDurationCpuMs": {"runs": [[2.1]] * 8}},
            "profilerOutputs": [
                {"type": "PerfettoTrace", "filename": f"sample_iter{i:03}_x.perfetto-trace"}
                for i in range(8)
            ],
        }
        for item in self.benchmark["profilerOutputs"]:
            (self.fixture / item["filename"]).write_bytes(b"trace")
        self.env = dict(
            os.environ, PATH=f"{root}:{os.environ['PATH']}", APKS_DIR=str(root),
            BENCH_APK=str(bench), FIXTURE=str(self.fixture), CALLS=str(self.calls),
            TEMPERATURE="295", BATTERY_STATUS="0", WINDOW_STATUS="0", LOCKED="false", PULL_STATUS="0",
        )

    def run_ab(self, **env):
        (self.fixture / "sample-benchmarkData.json").write_text(json.dumps({"benchmarks": [self.benchmark]}))
        return subprocess.run(
            ["bash", Path(__file__).with_name("ab.sh"), self.out, self.schedule],
            env={**self.env, **env}, capture_output=True, text=True, timeout=10,
        )

    def test_failedPullRetriesThenSkipsVerifiedInvocation(self):
        self.assertNotEqual(self.run_ab(PULL_STATUS="1").returncode, 0)
        self.assertFalse(self.dest.exists())
        (self.dest.parent / ".tmp.leftover").mkdir()
        result = self.run_ab()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(list(self.dest.rglob("*.perfetto-trace"))), 8)
        resumed = self.run_ab()
        self.assertEqual(resumed.returncode, 0, resumed.stderr)
        self.assertIn("skip ctl-r1 sample", resumed.stdout)
        self.assertEqual(self.calls.read_text().count("am instrument"), 2)

    def test_failedVerificationRetries(self):
        self.benchmark["repeatIterations"] = 7
        self.assertNotEqual(self.run_ab().returncode, 0)
        self.assertFalse(self.dest.exists())
        self.benchmark["repeatIterations"] = 8
        result = self.run_ab()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.calls.read_text().count("am instrument"), 2)

    def test_resumeRejectsIncompleteLegacyDirectory(self):
        self.dest.mkdir(parents=True)
        result = self.run_ab()
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn("skip", result.stdout)
        self.assertNotIn("am instrument", self.calls.read_text())

    def assert_rejected(self):
        result = self.run_ab()
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertFalse(self.dest.exists())

    def test_rejectsWrongMethod(self):
        self.benchmark["name"] = "other"
        self.assert_rejected()

    def test_rejectsWrongClass(self):
        self.benchmark["className"] = "Other"
        self.assert_rejected()

    def test_rejectsShortMetric(self):
        self.benchmark["metrics"]["memoryGpu"]["runs"].pop()
        self.assert_rejected()

    def test_rejectsShortSampledMetric(self):
        self.benchmark["sampledMetrics"]["frameOverrunMs"] = {"runs": [[1]] * 7}
        self.assert_rejected()

    def test_rejectsEmptyFrameRuns(self):
        self.benchmark["sampledMetrics"]["frameDurationCpuMs"]["runs"] = [[]] * 8
        self.assert_rejected()

    def test_rejectsMissingReferencedTrace(self):
        self.benchmark["profilerOutputs"][0]["filename"] = "missing.perfetto-trace"
        self.assert_rejected()

    def test_rejectsUnreferencedTraceOnDisk(self):
        (self.fixture / "extra_iter008_x.perfetto-trace").write_bytes(b"extra")
        self.assert_rejected()

    def test_rejectsDuplicateTrace(self):
        outputs = self.benchmark["profilerOutputs"]
        outputs[1] = outputs[0]
        self.assert_rejected()

    def test_rejectsAliasedTrace(self):
        outputs = self.benchmark["profilerOutputs"]
        outputs[1]["filename"] = "./" + outputs[0]["filename"]
        self.assert_rejected()

    def test_rejectsEmptyTrace(self):
        (self.fixture / self.benchmark["profilerOutputs"][0]["filename"]).write_bytes(b"")
        self.assert_rejected()

    def test_rejectsEscapingTrace(self):
        self.benchmark["profilerOutputs"][0]["filename"] = str(self.schedule)
        self.assert_rejected()

    def test_batteryFailureStopsBeforeInstrumentation(self):
        for temperature, status in (("", "1"), ("295", "1"), ("unknown", "0"), ("", "0")):
            with self.subTest(temperature=temperature, status=status):
                self.out = self.schedule.parent / f"out-{status}-{temperature}"
                result = self.run_ab(TEMPERATURE=temperature, BATTERY_STATUS=status)
                self.assertEqual(result.returncode, 6, result.stderr)
                self.assertIn("battery temperature", (self.out / "conditions.txt").read_text())
                self.assertNotIn("am instrument", self.calls.read_text())

    def test_largeWindowDumpDetectsKeyguard(self):
        result = self.run_ab(LOCKED="true")
        self.assertEqual(result.returncode, 3, result.stderr)
        self.assertNotIn("am instrument", self.calls.read_text())

    def test_windowQueryFailureStopsBeforeInstrumentation(self):
        self.assertNotEqual(self.run_ab(WINDOW_STATUS="1").returncode, 0)
        self.assertNotIn("am instrument", self.calls.read_text())

    def test_failedThermalLogQueryDiscardsPartialOutput(self):
        result = self.run_ab(THERMAL_STATUS="1")
        self.assertEqual(result.returncode, 0, result.stderr)
        log = (self.out / "conditions.txt").read_text()
        self.assertIn("Thermal Status: unavailable", log)
        self.assertNotIn("Thermal Status: 0", log)

    def test_validatesUnterminatedLastRowBeforeAdb(self):
        self.schedule.write_text("ctl-r1 ctl sample\nv-r1 missing sample")
        self.assertEqual(self.run_ab().returncode, 2)
        self.assertEqual(self.calls.read_text(), "")

    def test_runsUnterminatedRow(self):
        self.schedule.write_text("ctl-r1 ctl sample")
        result = self.run_ab()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.dest.is_dir())
        self.assertIn("am instrument", self.calls.read_text())

    def test_rejectsEmptyScheduleBeforeAdb(self):
        self.schedule.write_text("  \n\n")
        result = self.run_ab()
        self.assertEqual(result.returncode, 2)
        self.assertNotIn("== done", result.stdout)
        self.assertEqual(self.calls.read_text(), "")


if __name__ == "__main__":
    unittest.main()
