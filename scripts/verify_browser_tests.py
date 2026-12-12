"""Verify that each browser test task executed at least one test."""

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def verify_directory(directory: Path) -> int:
    if not directory.is_dir():
        raise ValueError(f"Browser test results directory does not exist: {directory}")

    reports = sorted(directory.glob("*.xml"))
    if not reports:
        raise ValueError(f"No JUnit XML reports in {directory}")

    executed = 0
    for report in reports:
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, LookupError, ValueError) as error:
            raise ValueError(f"Malformed JUnit report {report}: {error}") from error

        if root.tag not in {"testsuite", "testsuites"}:
            raise ValueError(f"Unexpected JUnit root element in {report}: {root.tag}")

        executed += sum(case.find("skipped") is None for case in root.iter("testcase"))

    if executed == 0:
        raise ValueError(f"No executed test cases in {directory}")
    return executed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directories", nargs="+", type=Path, help="Gradle browser test results directories")
    args = parser.parse_args()

    try:
        counts = [(directory, verify_directory(directory)) for directory in args.directories]
    except (OSError, ValueError) as error:
        print(f"Browser test verification failed: {error}", file=sys.stderr)
        return 1

    for directory, count in counts:
        print(f"{directory}: {count} executed test cases")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
