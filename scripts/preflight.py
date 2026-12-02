"""Picks the targeted Gradle checks for the current branch and runs them. See preflight.sh."""

import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

GRADLE_FLAGS = ["--no-scan", "-Phaze.disableAppleTargets", "-Pandroidx.baselineprofile.skipgeneration"]

# CI's `linux_build (checks)` shard in .github/workflows/build.yml; test_preflight.py keeps them equal.
FULL_TASKS = [
    "check", "assembleDebug",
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
    "--max-workers=3",
]

# Tasks for a module whose own files changed. Default: `check` (Spotless, Metalava, JVM and
# Android host tests; JS tests are disabled and Apple targets are off).
DIRECT_TASKS = {
    # CI runs the screenshot matrix gates instead of the module's raw test tasks.
    ":haze-screenshot-tests": ["spotlessCheck", "verifyScreenshotMatrixPr"],
    ":sample:android": ["check", "assembleDebug"],
}

# Tasks for a module that depends, directly or transitively, on a changed module.
# Default: `allTests`. Apps and doc/benchmark modules are left to CI.
DEPENDENT_TASKS = {
    ":haze-screenshot-tests": ["verifyScreenshotMatrixPr"],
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
    """Returns (Gradle tasks, Python test dirs, notes) for the changed repo-relative paths."""
    notes = []
    code = [p for p in paths if not is_docs(p)]
    if not code:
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

    device_modules = sorted({owning_project(p, root) for p in code if any(d in "/" + p for d in DEVICE_TEST_DIRS)})
    for project in device_modules:
        build_file = root / project[1:].replace(":", "/") / "build.gradle.kts"
        if "dev.chrisbanes.android.managed-devices" in build_file.read_text():
            notes.append(f"Device tests changed in {project}: not run; CI's emulator matrix covers them. "
                         f"Locally: ./gradlew {project}:pixel6Api31Check --no-scan")
        else:
            notes.append(f"Device tests changed in {project}: not run; CI's emulator matrix covers them "
                         f"(connected tests need a device or emulator).")
    if ":sample:macos" in changed:
        notes.append(":sample:macos builds only on an Apple host; CI's mac_build covers it.")
    notes.append("Apple targets and emulator tests stay in CI.")

    if full_reasons:
        notes[:0] = [f"Running CI's linux checks shard: {r}." for r in full_reasons]
        return list(FULL_TASKS), python_dirs, notes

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
        tasks += [f"{project}:{t}" for t in DEPENDENT_TASKS.get(project, ["allTests"])]
    tasks = [t for t in tasks if not t.startswith(":sample:macos:")]
    return tasks, python_dirs, notes


def changed_paths():
    def git(*args):
        return subprocess.run(["git", *args], cwd=ROOT, check=True, capture_output=True, text=True).stdout

    base = git("merge-base", "HEAD", "origin/main").strip()
    tracked = git("diff", "--name-only", "--no-renames", base).splitlines()
    untracked = git("ls-files", "--others", "--exclude-standard").splitlines()
    return sorted(set(tracked + untracked)), base


def main(argv):
    dry_run = "--dry-run" in argv
    unknown = [a for a in argv if a != "--dry-run"]
    if unknown:
        print(f"usage: scripts/preflight.sh [--dry-run]\nunknown arguments: {' '.join(unknown)}", file=sys.stderr)
        return 2

    paths, base = changed_paths()
    print(f"preflight: {len(paths)} changed path(s) since {base[:12]} (merge-base with origin/main)")
    if not paths:
        print("No changes.")
        return 0
    tasks, python_dirs, notes = plan(paths)
    for note in notes:
        print(f"note: {note}")

    commands = [["python3", "-m", "unittest", "discover", "-s", d, "-p", "test_*.py"] for d in python_dirs]
    if tasks:
        commands.append(["./gradlew", *tasks, *GRADLE_FLAGS])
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
