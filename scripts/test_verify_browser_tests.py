import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class VerifyBrowserTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.js = Path(directory.name) / "jsBrowserTest"
        self.wasm = Path(directory.name) / "wasmJsBrowserTest"

    def write_report(self, directory, xml, name="TEST-browser.xml"):
        directory.mkdir(exist_ok=True)
        (directory / name).write_text(xml, encoding="utf-8")

    def run_verifier(self):
        script = Path(__file__).with_name("verify_browser_tests.py")
        return subprocess.run(
            [sys.executable, str(script), str(self.js), str(self.wasm)],
            capture_output=True,
            text=True,
        )

    def assert_verification_fails(self, directory, message):
        result = self.run_verifier()
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn(str(directory), result.stderr)
        self.assertIn(message, result.stderr)

    def test_accepts_both_directories_and_counts_only_executed_cases(self):
        self.write_report(self.js, "<testsuite><testcase/><testcase><skipped/></testcase></testsuite>")
        self.write_report(self.js, "<testsuite><testcase/></testsuite>", name="TEST-other.xml")
        self.write_report(self.wasm, "<testsuites><testsuite><testcase/></testsuite></testsuites>")

        result = self.run_verifier()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"{self.js}: 2 executed test cases", result.stdout)
        self.assertIn(f"{self.wasm}: 1 executed test cases", result.stdout)

    def test_rejects_only_js_directory_missing_or_empty(self):
        self.write_report(self.wasm, "<testsuite><testcase/></testsuite>")
        self.assert_verification_fails(self.js, "does not exist")
        self.js.mkdir()
        self.assert_verification_fails(self.js, "No JUnit XML reports")

    def test_rejects_only_wasm_directory_missing_or_empty(self):
        self.write_report(self.js, "<testsuite><testcase/></testsuite>")
        self.assert_verification_fails(self.wasm, "does not exist")
        self.wasm.mkdir()
        self.assert_verification_fails(self.wasm, "No JUnit XML reports")

    def test_rejects_zero_test_cases(self):
        self.write_report(self.js, "<testsuite/>")
        self.write_report(self.wasm, "<testsuite><testcase/></testsuite>")
        self.assert_verification_fails(self.js, "No executed test cases")

    def test_rejects_all_skipped_test_cases(self):
        self.write_report(self.js, "<testsuite><testcase><skipped/></testcase></testsuite>")
        self.write_report(self.wasm, "<testsuite><testcase/></testsuite>")
        self.assert_verification_fails(self.js, "No executed test cases")

    def test_rejects_malformed_xml_even_with_a_valid_report(self):
        self.write_report(self.js, "<testsuite><testcase/></testsuite>")
        self.write_report(self.wasm, "<testsuite><testcase/></testsuite>")
        for xml in ("<testsuite>", '<?xml version="1.0" encoding="unknown"?><testsuite/>'):
            with self.subTest(xml=xml):
                self.write_report(self.wasm, xml, name="TEST-malformed.xml")
                self.assert_verification_fails(self.wasm, "Malformed JUnit report")

    def test_rejects_unexpected_root(self):
        self.write_report(self.js, "<report><testcase/></report>")
        self.write_report(self.wasm, "<testsuite><testcase/></testsuite>")
        self.assert_verification_fails(self.js, "Unexpected JUnit root element")


if __name__ == "__main__":
    unittest.main()
