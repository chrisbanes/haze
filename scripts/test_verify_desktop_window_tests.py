import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from verify_desktop_window_tests import EXPECTED_CLASS, EXPECTED_METHODS, verify_report


class VerifyDesktopWindowTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.report = Path(directory.name) / "report.xml"
        self.root = ET.Element("testsuites")
        self.suite = ET.SubElement(self.root, "testsuite")
        for name in sorted(EXPECTED_METHODS):
            ET.SubElement(self.suite, "testcase", name=f"{name}[jvm]", classname=EXPECTED_CLASS)

    def verify(self):
        ET.ElementTree(self.root).write(self.report)
        return verify_report(self.report)

    def test_accepts_all_passing_methods_with_or_without_jvm_suffix(self):
        self.suite[0].set("name", sorted(EXPECTED_METHODS)[0])
        self.assertEqual(self.verify(), sorted(EXPECTED_METHODS))

    def test_rejects_missing_and_malformed_reports(self):
        with self.assertRaisesRegex(ValueError, "does not exist"):
            verify_report(self.report)
        self.report.write_text("<testsuite>")
        with self.assertRaisesRegex(ValueError, "Malformed JUnit report"):
            verify_report(self.report)

    def test_rejects_nonzero_suite_totals(self):
        for suite in (self.root, self.suite):
            for attribute in ("failures", "errors", "skipped"):
                with self.subTest(suite=suite.tag, attribute=attribute):
                    suite.set(attribute, "1")
                    with self.assertRaisesRegex(ValueError, f"reports 1 {attribute}"):
                        self.verify()
                    del suite.attrib[attribute]

    def test_rejects_case_outcomes_without_suite_totals(self):
        for tag in ("failure", "error", "skipped"):
            with self.subTest(tag=tag):
                outcome = ET.SubElement(self.suite[0], tag)
                with self.assertRaisesRegex(ValueError, f"contains <{tag}>"):
                    self.verify()
                self.suite[0].remove(outcome)

    def test_rejects_wrong_test_class(self):
        self.suite[0].set("classname", "OtherTest")
        with self.assertRaisesRegex(ValueError, "Unexpected test class"):
            self.verify()

    def test_rejects_wrong_test_set(self):
        missing = sorted(EXPECTED_METHODS)[0]
        self.suite[0].set("name", "unexpectedTest")
        with self.assertRaisesRegex(ValueError, f"missing=.*{missing}.*unexpected=.*unexpectedTest"):
            self.verify()

    def test_rejects_duplicates_after_jvm_normalization(self):
        ET.SubElement(self.suite, "testcase", name=sorted(EXPECTED_METHODS)[0], classname=EXPECTED_CLASS)
        with self.assertRaisesRegex(ValueError, "Duplicate test cases"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
