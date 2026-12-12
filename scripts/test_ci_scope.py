import subprocess
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).with_name("ci_scope.sh")


class CiScopeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = Path(directory.name) / "repo"
        self.repo.mkdir()
        self.git("init", "-q")
        self.git("config", "user.email", "test@example.com")
        self.git("config", "user.name", "Test")
        self.git("remote", "add", "origin", str(self.repo))
        self.commit({"README.md": "initial", "haze/src/commonMain/kotlin/Haze.kt": "initial"})
        self.before = self.git("rev-parse", "HEAD").stdout.strip()

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.repo, check=True, capture_output=True, text=True)

    def commit(self, files):
        for name, content in files.items():
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        self.git("add", "--all")
        self.git("commit", "-qm", "Fixture")

    def scope(self, event="pull_request", after="HEAD"):
        result = subprocess.run(
            ["sh", str(SCRIPT), event, self.before, after],
            cwd=self.repo, check=True, capture_output=True, text=True,
        )
        return dict(line.split("=", 1) for line in result.stdout.split())

    def test_android_only_pull_request_skips_apple(self):
        self.commit({
            "haze/src/androidMain/kotlin/Haze.android.kt": "new",
            "haze-blur/src/androidDeviceTest/kotlin/BlurTest.kt": "new",
            "haze-blur/src/javaTest/kotlin/SharedTest.kt": "new",
            "haze/src/jvmTest/kotlin/HazeTest.kt": "new",
            "sample/android/src/main/baseline-prof.txt": "new",
            "internal/benchmark/src/main/kotlin/Benchmark.kt": "new",
            "haze-screenshot-tests/screenshots/android/glass.webp": "new",
            "docs/guide.md": "new",
        })
        self.assertEqual(self.scope(), {"run_build": "true", "run_apple": "false", "run_materials_browser": "true"})

    def test_common_source_runs_apple(self):
        self.commit({"haze/src/commonMain/kotlin/Haze.kt": "updated"})
        self.assertEqual(self.scope()["run_apple"], "true")

    def test_skiko_source_runs_apple(self):
        self.commit({"haze/src/skikoMain/kotlin/Haze.skiko.kt": "new"})
        self.assertEqual(self.scope()["run_apple"], "true")

    def test_library_desktop_golden_skips_apple(self):
        self.commit({"haze-screenshot-tests/screenshots/desktop/glass.webp": "new"})
        self.assertEqual(self.scope(), {"run_build": "true", "run_apple": "false", "run_materials_browser": "false"})

    def test_mixed_change_runs_apple(self):
        self.commit({
            "haze/src/androidMain/kotlin/Haze.android.kt": "new",
            "haze/src/appleMain/kotlin/Haze.apple.kt": "new",
        })
        self.assertEqual(self.scope()["run_apple"], "true")

    def test_build_file_in_allowlisted_directory_runs_apple(self):
        self.commit({"sample/android/build.gradle.kts": "updated"})
        self.assertEqual(self.scope()["run_apple"], "true")

    def test_unknown_path_runs_apple(self):
        self.commit({"gradle/libs.versions.toml": "updated"})
        self.assertEqual(self.scope()["run_apple"], "true")

    def test_push_always_runs_apple(self):
        self.commit({"haze/src/androidMain/kotlin/Haze.android.kt": "new"})
        self.assertEqual(self.scope(event="push"), {"run_build": "true", "run_apple": "true", "run_materials_browser": "true"})

    def test_diff_failure_runs_everything(self):
        self.assertEqual(self.scope(after="missing"), {"run_build": "true", "run_apple": "true", "run_materials_browser": "true"})

    def test_docs_only_pull_request_skips_build(self):
        self.commit({"docs/guide.md": "new"})
        self.assertEqual(self.scope()["run_build"], "false")
        self.assertEqual(self.scope()["run_materials_browser"], "false")

    def test_schedule_skips_build(self):
        self.assertEqual(self.scope(event="schedule")["run_build"], "false")
        self.assertEqual(self.scope(event="schedule")["run_materials_browser"], "false")

    def test_materials_and_its_dependencies_run_browser_tests(self):
        for path in (
            "haze-materials/src/commonTest/kotlin/CupertinoMaterialsTest.kt",
            "haze-utils/src/commonMain/kotlin/Foo.kt",
            ".github/workflows/build.yml",
            "scripts/verify_browser_tests.py",
        ):
            with self.subTest(path=path):
                self.before = self.git("rev-parse", "HEAD").stdout.strip()
                self.commit({path: "new"})
                self.assertEqual(self.scope()["run_materials_browser"], "true")


if __name__ == "__main__":
    unittest.main()
