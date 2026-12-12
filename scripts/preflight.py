"""Picks the targeted Gradle checks for the current branch and runs them. See preflight.sh."""

import re
import shlex
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

GRADLE_FLAGS = ["--no-scan", "-Phaze.disableAppleTargets", "-Pandroidx.baselineprofile.skipgeneration"]
REPOSITORY_CHECK = ":checkRepositoryConventions"
MATERIALS_BROWSER_TASKS = [":haze-materials:jsBrowserTest", ":haze-materials:wasmJsBrowserTest"]

# CI's `linux_build (checks)` shard in .github/workflows/build.yml; test_preflight.py keeps them equal.
CHECKS_TASKS = [
    "check", "assembleDebug",
    ":internal:layoutlib-smoke:validateDebugScreenshotTest",
    "-x", ":haze-glass:jvmTest",
    "-x", ":haze-screenshot-tests:jvmTest",
    "-x", ":sample:screenshot-tests:jvmTest",
    "-x", ":haze-screenshot-tests:testAndroidHostTest",
    "-x", ":sample:android:check",
    "-x", ":sample:android:assembleDebug",
    "-x", ":sample:desktop:check",
    "-x", ":sample:screenshot-tests:check",
    "-x", ":sample:shared:check",
    "-x", ":sample:web:check",
    # The browser job runs independently of the main checks shard.
    *[arg for task in MATERIALS_BROWSER_TASKS for arg in ("-x", task)],
    "--max-workers=3",
]

# Every Linux Gradle job in .github/workflows/build.yml, run separately as CI does: one combined
# invocation would let the checks shard's `-x` exclusions skip the other jobs' tasks.
FULL_RUNS = [
    CHECKS_TASKS,
    [
        ":sample:android:check", ":sample:android:assembleDebug", ":sample:desktop:check",
        ":sample:screenshot-tests:check", ":sample:shared:check", ":sample:web:check",
        "-x", ":sample:screenshot-tests:jvmTest",
    ],
    [":haze-glass:jvmTest"],
    [":haze-screenshot-tests:verifyScreenshotMatrixJvm", ":sample:screenshot-tests:jvmTest"],
    MATERIALS_BROWSER_TASKS,
    [":haze-screenshot-tests:verifyScreenshotMatrixAndroid"],
]

DESKTOP_WINDOW_NOTE = (
    ":haze's real-window Desktop tests are not run (they need a display); CI runs them. Locally on "
    "Linux: SKIKO_RENDER_API=SOFTWARE xvfb-run -a ./gradlew :haze:verifyDesktopWindowTests "
    "-Phaze.disableAppleTargets --no-scan (see docs/agents/desktop-window-tests.md)."
)

# Tasks for a module whose own files changed. Default: `check` (Spotless, Metalava, JVM and
# Android host tests, plus the browser pilot in haze-materials; Apple targets are off).
DIRECT_TASKS = {
    # CI runs the screenshot matrix gates instead of the module's raw test tasks.
    ":haze-screenshot-tests": ["spotlessCheck", "verifyScreenshotMatrixPr"],
    ":internal:layoutlib-smoke": ["spotlessCheck", "validateDebugScreenshotTest"],
    ":sample:android": ["check", "assembleDebug"],
}

# Tasks for a module that depends, directly or transitively, on a changed module.
# Default: `jvmTest`, the fast inner loop; CI runs every target. Screenshot suites, apps and
# doc/benchmark modules are left to CI, which runs them on every non-docs PR.
DEPENDENT_TASKS = {
    ":haze-screenshot-tests": [],
    ":sample:screenshot-tests": [],
    ":internal:layoutlib-smoke": ["validateDebugScreenshotTest"],
    ":sample:shared": [],
    ":sample:android": [],
    ":sample:desktop": [],
    ":sample:web": [],
    ":sample:macos": [],
    ":internal:benchmark": [],
    ":internal:dokka": [],
}

DEVICE_TEST_DIRS = ("/src/androidDeviceTest/", "sample/android/src/androidTest/")


def python_test_dir(path):
    """The Python suite CI's `changes` job runs for this path: anything in scripts/, or benchmark .py files."""
    if path.startswith("scripts/"):
        return "scripts"
    if path.startswith("internal/benchmark/") and path.endswith(".py"):
        return "internal/benchmark"
    return None


def is_docs(path):
    return path.endswith(".md") or path.startswith(("docs/", "site/"))


def is_build_logic(path):
    return (
        path.startswith("gradle/")
        or path.endswith(".gradle.kts")
        or path in ("gradle.properties", ".editorconfig")
        or path.startswith("gradlew")
    )


def projects(root=ROOT):
    """Gradle project paths from settings.gradle.kts, including the Apple-host-only ones."""
    settings = (root / "settings.gradle.kts").read_text()
    return sorted(set(re.findall(r'"(:[\w:-]+)"', settings)))


def accessor(project):
    """`:haze-glass-material3` -> `hazeGlassMaterial3`, as in Gradle's type-safe project accessors."""
    return ".".join(re.sub(r"-(\w)", lambda m: m.group(1).upper(), s) for s in project[1:].split(":"))


def dependents(root=ROOT):
    """Maps each project to the projects whose build file references it via `projects.*`."""
    by_accessor = {accessor(p): p for p in projects(root)}
    result = {p: set() for p in projects(root)}
    for project in projects(root):
        build_file = root / project[1:].replace(":", "/") / "build.gradle.kts"
        if not build_file.exists():
            continue
        for line in build_file.read_text().splitlines():
            # A baseline-profile producer is not on the consumer's compile or test classpath.
            if "baselineProfile(" in line:
                continue
            for ref in re.findall(r"\bprojects\.([\w.]+)", line):
                if ref in by_accessor:
                    result[by_accessor[ref]].add(project)
    return result


def owning_project(path, root=ROOT):
    dirs = {p[1:].replace(":", "/") + "/": p for p in projects(root)}
    matches = [d for d in dirs if path.startswith(d)]
    return dirs[max(matches, key=len)] if matches else None


def plan(paths, root=ROOT):
    """Returns (Gradle task lists, one per invocation; Python test dirs; notes) for the changed paths."""
    notes = []
    code = [p for p in paths if not is_docs(p)]
    if not code:
        if "CHANGELOG.md" in paths:
            return [[REPOSITORY_CHECK]], [], ["Checking changelog references."]
        return [], [], ["Docs-only change: no Gradle checks needed."]

    python_dirs = sorted({d for p in code if (d := python_test_dir(p))})
    changed = set()
    full_reasons = []
    for path in code:
        if path.startswith(".github/"):
            notes.append(f"{path}: workflow changes are only exercised by CI.")
            continue
        if python_test_dir(path):
            continue
        if is_build_logic(path):
            full_reasons.append(f"{path} is build logic")
            continue
        project = owning_project(path, root)
        if project is None:
            full_reasons.append(f"{path} is not in a known module")
        else:
            changed.add(project)

    # A deleted or renamed module has no owner in the current settings; full_reasons covers it.
    device_modules = sorted({
        project for p in code if any(d in "/" + p for d in DEVICE_TEST_DIRS)
        if (project := owning_project(p, root)) is not None
    })
    for project in device_modules:
        build_file = root / project[1:].replace(":", "/") / "build.gradle.kts"
        if build_file.exists() and "dev.chrisbanes.android.managed-devices" in build_file.read_text():
            notes.append(f"Device tests changed in {project}: not run; CI's emulator matrix covers them. "
                         f"Locally: ./gradlew {project}:pixel6Api31Check --no-scan")
        else:
            notes.append(f"Device tests changed in {project}: not run; CI's emulator matrix covers them "
                         f"(connected tests need a device or emulator).")
    if ":sample:macos" in changed:
        notes.append(":sample:macos builds only on an Apple host; CI's mac_build covers it.")
    notes.append("Apple targets and emulator tests stay in CI.")

    if full_reasons:
        notes[:0] = [f"Running every CI Linux Gradle job: {r}." for r in full_reasons]
        notes.append(DESKTOP_WINDOW_NOTE)
        return [list(run) for run in FULL_RUNS], python_dirs, notes

    graph = dependents(root)
    affected, queue = set(), list(changed)
    while queue:
        for dependent in graph.get(queue.pop(), ()):
            if dependent not in affected and dependent not in changed:
                affected.add(dependent)
                queue.append(dependent)

    tasks = []
    for project in sorted(changed):
        tasks += [f"{project}:{t}" for t in DIRECT_TASKS.get(project, ["check"])]
    for project in sorted(affected):
        tasks += [f"{project}:{t}" for t in DEPENDENT_TASKS.get(project, ["jvmTest"])]
    if ":haze-materials" in changed | affected:
        tasks += MATERIALS_BROWSER_TASKS
    tasks = [t for t in tasks if not t.startswith(":sample:macos:")]
    if changed or "CHANGELOG.md" in paths:
        tasks.insert(0, REPOSITORY_CHECK)
    if ":haze" in changed or ":haze" in affected:
        notes.append(DESKTOP_WINDOW_NOTE)
    return ([tasks] if tasks else []), python_dirs, notes


def git(*args, cwd=ROOT):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout


def changed_paths():
    base = git("merge-base", "HEAD", "origin/main").strip()
    tracked = git("diff", "--name-only", "--no-renames", base).splitlines()
    untracked = git("ls-files", "--others", "--exclude-standard").splitlines()
    return sorted(set(tracked + untracked)), base


def main(argv):
    if len(argv) == 3 and argv[0] == "--materials-browser":
        paths = git("diff", "--name-only", "--no-renames", "-z", *argv[1:], "--", cwd=Path.cwd()).split("\0")[:-1]
        runs, _, _ = plan(paths)
        check_wiring = {
            ".github/workflows/build.yml",
            "scripts/ci_scope.sh",
            "scripts/preflight.py",
            "scripts/preflight.sh",
            "scripts/verify_browser_tests.py",
        }
        selected = bool(check_wiring.intersection(paths)) or any(
            all(task in run for task in MATERIALS_BROWSER_TASKS) for run in runs
        )
        print(str(selected).lower())
        return 0

    dry_run = "--dry-run" in argv
    print_commands = "--print-commands" in argv
    unknown = [a for a in argv if a not in ("--dry-run", "--print-commands")]
    if unknown:
        print(
            "usage: scripts/preflight.sh [--dry-run | --print-commands | --materials-browser BEFORE AFTER]\n"
            f"unknown arguments: {' '.join(unknown)}",
            file=sys.stderr,
        )
        return 2

    paths, base = changed_paths()
    if not print_commands:
        print(f"preflight: {len(paths)} changed path(s) since {base[:12]} (merge-base with origin/main)")
    if not paths:
        if not print_commands:
            print("No changes.")
        return 0
    runs, python_dirs, notes = plan(paths)
    if not print_commands:
        for note in notes:
            print(f"note: {note}")

    commands = [["python3", "-m", "unittest", "discover", "-s", d, "-p", "test_*.py"] for d in python_dirs]
    commands += [["./gradlew", *tasks, *GRADLE_FLAGS] for tasks in runs]
    if print_commands:
        for command in commands:
            print(shlex.join(command))
        return 0
    for command in commands:
        print("$ " + " ".join(command), flush=True)
        if dry_run:
            continue
        start = time.monotonic()
        status = subprocess.run(command, cwd=ROOT).returncode
        print(f"preflight: exit {status} after {time.monotonic() - start:.0f}s", flush=True)
        if status:
            return status
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
