"""Run with: python3 -m unittest discover -s internal/benchmark -p 'test_collect.py'."""

import unittest

from gpu_power_ab.collect import parse_window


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


if __name__ == "__main__":
    unittest.main()
