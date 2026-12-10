import contextlib
import io
import re
import unittest
from unittest import mock
from pathlib import Path

import preflight

ROOT = Path(__file__).resolve().parent.parent


class PreflightPlanTest(unittest.TestCase):
    def plan(self, *paths):
        runs, python_dirs, notes = preflight.plan(list(paths))
        return [task for run in runs for task in run], python_dirs, notes

    def test_docs_only_runs_nothing(self):
        tasks, python_dirs, notes = self.plan("README.md", "docs/performance.md", "haze/README.md")
        self.assertEqual(tasks, [])
        self.assertEqual(python_dirs, [])
        self.assertIn("Docs-only", notes[0])

    def test_changelog_only_runs_repository_checks(self):
        tasks, _, _ = self.plan("CHANGELOG.md", "docs/performance.md")
        self.assertEqual(tasks, [":checkRepositoryConventions"])

    def test_glass_change_runs_dependent_screenshot_suites(self):
        tasks, _, _ = self.plan("haze-glass/src/commonMain/kotlin/dev/chrisbanes/haze/glass/GlassOptics.kt")
        self.assertIn(":haze-glass:check", tasks)
        # haze-glass -> sample:shared -> sample:screenshot-tests caught GlassRefreshAndroidScreenshotTest.
        self.assertIn(":sample:screenshot-tests:allTests", tasks)
        self.assertIn(":haze-screenshot-tests:verifyScreenshotMatrixPr", tasks)
        self.assertIn(":haze-blur:allTests", tasks)
        self.assertNotIn(":sample:android:check", tasks)
        self.assertNotIn(":sample:shared:allTests", tasks)

    def test_blur_change_runs_its_checks_and_dependents(self):
        tasks, _, _ = self.plan("haze-blur/src/androidMain/kotlin/Foo.kt", "haze-blur/api/api.txt")
        self.assertEqual(tasks.count(":haze-blur:check"), 1)
        self.assertIn(":haze-materials:allTests", tasks)
        self.assertIn(":sample:screenshot-tests:allTests", tasks)
        self.assertNotIn(":haze-glass:allTests", tasks)
        self.assertNotIn(":haze:allTests", tasks)

    def test_materials_browser_tests_run_only_when_affected(self):
        for module in ("haze-materials", "haze-blur", "haze", "haze-utils"):
            with self.subTest(module=module):
                tasks, _, _ = self.plan(f"{module}/src/commonMain/kotlin/Foo.kt")
                for task in preflight.MATERIALS_BROWSER_TASKS:
                    self.assertEqual(tasks.count(task), 1)
        tasks, _, _ = self.plan("sample/web/src/jsMain/kotlin/Main.kt")
        self.assertTrue(set(preflight.MATERIALS_BROWSER_TASKS).isdisjoint(tasks))

    def test_screenshot_module_change_uses_ci_gate(self):
        tasks, _, _ = self.plan("haze-screenshot-tests/src/jvmTest/kotlin/Foo.kt")
        self.assertEqual(
            tasks,
            [":checkRepositoryConventions", ":haze-screenshot-tests:spotlessCheck", ":haze-screenshot-tests:verifyScreenshotMatrixPr"],
        )

    def test_layoutlib_smoke_runs_for_haze_sources_and_smoke_changes(self):
        for module in ("haze", "haze-blur", "haze-glass", "internal/layoutlib-smoke"):
            with self.subTest(module=module):
                tasks, _, _ = self.plan(f"{module}/src/Foo.kt")
                self.assertEqual(tasks.count(":internal:layoutlib-smoke:validateDebugScreenshotTest"), 1)

    def test_benchmark_change_does_not_cascade_through_baseline_profiles(self):
        tasks, _, _ = self.plan("internal/benchmark/src/main/kotlin/Foo.kt")
        self.assertEqual(tasks, [":checkRepositoryConventions", ":internal:benchmark:check"])

    def test_build_logic_and_unknown_paths_fail_closed(self):
        for path in (
            "gradle/libs.versions.toml",
            "gradle/build-logic/convention/src/main/kotlin/Foo.kt",
            "gradle.properties",
            "settings.gradle.kts",
            "build.gradle.kts",
            "haze-blur/build.gradle.kts",
            "some-new-dir/Foo.kt",
        ):
            with self.subTest(path=path):
                runs, _, notes = preflight.plan([path, "haze-blur/src/commonMain/kotlin/Foo.kt"])
                self.assertEqual(runs, preflight.FULL_RUNS)
                self.assertIn(path, notes[0])

    def test_full_runs_match_ci_linux_jobs(self):
        workflow = (ROOT / ".github/workflows/build.yml").read_text()
        shards = workflow.split("linux_build_shards:", 1)[1].split("runs-on:", 1)[0]
        ci_runs = [
            (block or inline).split()
            for block, inline in re.findall(r"tasks: (?:>-\n((?:[ ]{14}\S.*\n)+)|(\S.*)\n)", shards)
        ]
        self.assertEqual(ci_runs, preflight.FULL_RUNS[:-2])
        for run in preflight.FULL_RUNS[-2:]:
            self.assertIn("./gradlew " + " ".join(run), workflow)

    def test_deleted_module_with_device_tests_falls_back(self):
        runs, _, _ = preflight.plan(["removed-module/src/androidDeviceTest/kotlin/FooTest.kt"])
        self.assertEqual(runs, preflight.FULL_RUNS)

    def test_haze_change_notes_desktop_window_tests(self):
        _, _, notes = self.plan("haze/src/jvmTest/kotlin/dev/chrisbanes/haze/HazeDesktopWindowRenderingTest.kt")
        self.assertIn(preflight.DESKTOP_WINDOW_NOTE, notes)
        _, _, notes = self.plan("haze-blur/src/androidMain/kotlin/Foo.kt")
        self.assertNotIn(preflight.DESKTOP_WINDOW_NOTE, notes)

    def test_python_changes_run_their_suites(self):
        tasks, python_dirs, _ = self.plan("scripts/is_docs_only_push.sh", "internal/benchmark/compare.py")
        self.assertEqual(tasks, [])
        self.assertEqual(python_dirs, ["internal/benchmark", "scripts"])

    def test_device_test_changes_print_managed_device_task(self):
        tasks, _, notes = self.plan("haze-blur/src/androidDeviceTest/kotlin/FooInstrumentationTest.kt")
        self.assertIn(":haze-blur:check", tasks)
        self.assertTrue(any(":haze-blur:pixel6Api31Check" in note for note in notes))

    def test_every_module_build_file_dependency_is_resolved(self):
        graph = preflight.dependents()
        self.assertIn(":sample:screenshot-tests", graph[":sample:shared"])
        self.assertIn(":haze-screenshot-tests", graph[":haze-glass-material3"])
        for project in preflight.projects():
            build_file = ROOT / project[1:].replace(":", "/") / "build.gradle.kts"
            refs = set(re.findall(r"\bprojects\.([\w.]+)", build_file.read_text()))
            with self.subTest(project=project):
                self.assertEqual(refs - {preflight.accessor(p) for p in preflight.projects()}, set())


class PrintCommandsTest(unittest.TestCase):
    def print_commands(self, paths):
        out = io.StringIO()
        with mock.patch.object(preflight, "changed_paths", return_value=(paths, "0" * 40)):
            with contextlib.redirect_stdout(out):
                status = preflight.main(["--print-commands"])
        return status, out.getvalue()

    def test_print_commands_emits_only_commands_in_run_order(self):
        status, out = self.print_commands(["scripts/preflight.py", "haze-blur/src/commonMain/kotlin/Foo.kt"])
        self.assertEqual(status, 0)
        lines = out.splitlines()
        self.assertEqual(lines[0], "python3 -m unittest discover -s scripts -p 'test_*.py'")
        self.assertTrue(len(lines) > 1)
        self.assertTrue(all(line.startswith("./gradlew ") for line in lines[1:]))
        self.assertIn(":haze-blur:check", lines[1])

    def test_print_commands_without_changes_prints_nothing(self):
        self.assertEqual(self.print_commands([]), (0, ""))


if __name__ == "__main__":
    unittest.main()
