#!/bin/bash
# Same-session A/B of sample APKs under one fixed benchmark APK on one attached device.
# usage: ab.sh <outdir> <schedule-file>
#   Schedule lines: "<label> <apk-dir-name> <method>", e.g. "ctl-r1 ctl sourceUpdateContainer2".
#     <method> is a GlassProfilingBenchmark method. Blank lines are skipped.
#   Environment:
#     APKS_DIR       Archive of APKs. Default: <repo>/internal/benchmark/build/gpu-power-ab/apks
#                    The sample APK for a line is $APKS_DIR/<apk-dir-name>/android-benchmarkRelease.apk.
#     BENCH_APK      Benchmark APK used for every invocation.
#                    Default: $APKS_DIR/benchmark/benchmark-benchmarkRelease.apk
#     ANDROID_SERIAL The device adb targets; required when several devices are attached.
#   The benchmark APK and every scheduled sample APK must exist before any adb call is made.
#   Before each invocation the script waits until the battery is at or below 30.0 C
#   (temperature <= 300 tenths of a degree), polling every 30 s.
#   While running, the Google app is disabled and fixed-performance mode is on. On every
#   exit path, including INT and TERM, fixed-performance is turned off and the Google app
#   is re-enabled only if it was enabled before the run. A cleanup step that fails logs a WARNING
#   with the manual adb command to <outdir>/conditions.txt; the exit status is unchanged.
#   Exit codes: 1 an adb command or archive verification failed,
#   2 an APK is missing or the schedule is empty, 3 keyguard showing, 4 Google app running,
#   5 instrument failure, 6 invalid battery temperature, 130 INT, 143 TERM.
# Resumable: invocations with a verified <outdir>/<label>/<method> directory are skipped, so
#   rerun with the same arguments after a failure.
set -euo pipefail
R=$(cd "$(dirname "$0")/../../.." && pwd)
out=$1; schedule=$2
verifier="$R/internal/benchmark/gpu_power_ab/verify_invocation.py"
APKS_DIR=${APKS_DIR:-$R/internal/benchmark/build/gpu-power-ab/apks}
BENCH=${BENCH_APK:-$APKS_DIR/benchmark/benchmark-benchmarkRelease.apk}

# Fail closed before the trap and before any adb call. The schedule is re-read later on fd 3.
missing=0
has_rows=0
[ -f "$BENCH" ] || { echo "missing benchmark APK: $BENCH" >&2; missing=1; }
while read -r label build _ || [ -n "$label" ]; do
  [ -z "$label" ] && continue
  has_rows=1
  apk="$APKS_DIR/$build/android-benchmarkRelease.apk"
  [ -f "$apk" ] || { echo "missing sample APK for $label: $apk" >&2; missing=1; }
done < "$schedule"
[ "$has_rows" -eq 1 ] || { echo "empty schedule: $schedule" >&2; exit 2; }
[ "$missing" -eq 0 ] || exit 2

mkdir -p "$out"
PKG=dev.chrisbanes.haze.baselineprofile
OUT=/sdcard/Android/media/$PKG/additional_test_output
GAPP=com.google.android.googlequicksearchbox
log() { echo "$*" | tee -a "$out/conditions.txt"; }

# Empty until recorded: 1 = disabled before the run, 0 = enabled before the run.
gapp_disabled_before=
# Logging in cleanup is best effort: a failed conditions.txt write must not stop the adb commands.
note() { log "$@" || echo "WARNING: could not append to $out/conditions.txt: $*" >&2; }
# Try both cleanup steps and log each outcome. A failed step logs the manual recovery command and
# leaves the exit status alone, so a cleanup warning does not turn a finished run into a failure.
restore() {
  if adb shell cmd power set-fixed-performance-mode-enabled false; then
    note "restored $(date +%T): fixed-performance off"
  else
    note "WARNING $(date +%T): fixed-performance may still be on; run: adb shell cmd power set-fixed-performance-mode-enabled false"
  fi
  if [ "$gapp_disabled_before" = 0 ]; then
    if adb shell pm enable $GAPP >/dev/null; then
      note "restored $(date +%T): $GAPP enabled (was enabled before)"
    else
      note "WARNING $(date +%T): $GAPP may still be disabled; run: adb shell pm enable $GAPP"
    fi
  else
    note "restored $(date +%T): $GAPP left as is (disabled-before=${gapp_disabled_before:-unrecorded})"
  fi
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Capture the listing first so a failed adb call stops the script with the state still unrecorded.
gapp_list=$(adb shell pm list packages -d)
gapp_disabled_before=$(grep -c "$GAPP" <<<"$gapp_list" || true)
log "== session $(date '+%F %T') build $(adb shell getprop ro.build.id) $GAPP disabled-before=$gapp_disabled_before"
adb shell am start -a android.settings.SETTINGS >/dev/null
adb shell pm disable-user --user 0 $GAPP >/dev/null
sleep 2
adb shell pidof $GAPP && { log "google app still running"; exit 4; }
adb shell input keyevent KEYCODE_HOME
adb shell cmd power set-fixed-performance-mode-enabled true
adb install -r -d -t "$BENCH" >/dev/null
log "benchmark apk $(shasum -a 256 "$BENCH" | cut -c1-16)"

seq=0
# fd 3: adb shell would otherwise consume the schedule from stdin.
while read -r label build method <&3 || [ -n "$label" ]; do
  [ -z "$label" ] && continue
  seq=$((seq + 1))
  dest="$out/$label/$method"
  test_selector="dev.chrisbanes.haze.GlassProfilingBenchmark#$method"
  if [ -d "$dest" ]; then
    python3 -I "$verifier" "$dest" "$test_selector"
    echo "skip $label $method"
    continue
  fi
  while true; do
    if ! t=$(adb shell dumpsys battery | awk '/temperature/{print $2}') || ! [[ $t =~ ^[0-9]+$ ]]; then
      log "invalid battery temperature before $label $method: $t"
      exit 6
    fi
    [ "$t" -le 300 ] && break
    sleep 30
  done
  window=$(adb shell dumpsys window)
  grep -q "isKeyguardShowing=true" <<<"$window" && { log "keyguard before $label $method"; exit 3; }
  adb shell pidof $GAPP >/dev/null && { log "google app running before $label $method"; exit 4; }
  apk="$APKS_DIR/$build/android-benchmarkRelease.apk"
  adb install -r -d "$apk" >/dev/null
  adb shell rm -rf "$OUT"; adb shell mkdir -p "$OUT"
  thermal=$(adb shell dumpsys thermalservice) || thermal=
  status=$(grep -m1 'Thermal Status' <<<"$thermal") || status="Thermal Status: unavailable"
  log "-- #$seq $label $build $method $(date +%T) batt=$t $status sample=$(shasum -a 256 "$apk" | cut -c1-16)"
  adb shell am instrument -w -e class "$test_selector" \
    -e additionalTestOutputDir "$OUT" -e androidx.benchmark.suppressErrors EMULATOR \
    "$PKG/androidx.test.runner.AndroidJUnitRunner" > "$out/instrument-$label-$method.log" 2>&1
  grep -q "OK (1 test)" "$out/instrument-$label-$method.log" || { log "instrument failed: $label $method"; exit 5; }
  mkdir -p "$out/$label"
  tmp=$(mktemp -d "$out/$label/.tmp.XXXXXX")
  adb pull "$OUT" "$tmp" >/dev/null
  python3 -I "$verifier" "$tmp" "$test_selector"
  mv "$tmp" "$dest"
done 3< "$schedule"
[ "$seq" -gt 0 ] || { echo "empty schedule: $schedule" >&2; exit 2; }
log "== done $(date +%T)"
