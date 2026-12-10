#!/bin/sh

# Prints the Build workflow's job scope as GITHUB_OUTPUT lines.
# Fails closed: anything it cannot decide runs.

set -u

event=$1
before=$2
after=$3

run_build=true
run_apple=true
run_materials_browser=false

case $event in
  # Scheduled runs cover secondary Android versions without building or publishing everything.
  schedule) run_build=false ;;
  push | pull_request)
    docs_only=$(sh "$(dirname "$0")/is_docs_only_push.sh" "$before" "$after") || docs_only=false
    if [ "$docs_only" = true ]; then
      run_build=false
    fi
    ;;
esac

# Succeeds only when every changed path is outside the Apple (iOS/macOS) compilation. Shared
# source sets (commonMain, skikoMain, appleMain...), build logic and unknown paths fail.
apple_unaffected() {
  files=$(git -c core.quotepath=off diff --name-only --no-renames "$before" "$after") || return 1
  [ -n "$files" ] || return 1
  printf '%s\n' "$files" | while IFS= read -r path; do
    case $path in
      *.gradle.kts) exit 1 ;;
      *.md | docs/*) ;;
      # Source sets that Apple targets never compile (see addDefaultHazeTargets); javaTest only
      # feeds androidHostTest and jvmTest, kameraMain only androidMain and jvmMain.
      */src/android*/* | */src/jvm*/* | */src/js*/* | */src/wasmJs*/* | */src/javaTest/*) ;;
      sample/shared/src/kameraMain/*) ;;
      # Leaf apps and Android/JVM-only modules that no Apple target depends on.
      sample/android/* | sample/desktop/* | sample/web/* | internal/benchmark/*) ;;
      haze-screenshot-tests/src/* | sample/screenshot-tests/src/*) ;;
      # Android and Desktop Roborazzi goldens. Screenshot-test modules build only Android and JVM.
      haze-screenshot-tests/screenshots/* | sample/screenshot-tests/screenshots/*) ;;
      *) exit 1 ;;
    esac
  done
}

# Pushes always build Apple targets: deploy depends on mac_build.
if [ "$event" = pull_request ] && [ "$run_build" = true ] && apple_unaffected; then
  run_apple=false
fi

if [ "$run_build" = true ]; then
  run_materials_browser=true
  case $event in
    push | pull_request)
      run_materials_browser=$(sh "$(dirname "$0")/preflight.sh" --materials-browser "$before" "$after") || run_materials_browser=true
      ;;
  esac
fi

echo "run_build=$run_build"
echo "run_apple=$run_apple"
echo "run_materials_browser=$run_materials_browser"
