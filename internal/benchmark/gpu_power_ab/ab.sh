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
#   Exit codes: 1 an adb command failed or an invocation did not produce 8 iterations and 8 traces,
#   2 an APK is missing, 3 keyguard showing, 4 Google app running,
#   5 instrument failure, 130 INT, 143 TERM.
# Resumable: invocations whose <outdir>/<label>/<method> directory exists are skipped, so
#   rerun with the same arguments after a failure.
set -euo pipefail
R=$(cd "$(dirname "$0")/../../.." && pwd)
out=$1; schedule=$2
APKS_DIR=${APKS_DIR:-$R/internal/benchmark/build/gpu-power-ab/apks}
BENCH=${BENCH_APK:-$APKS_DIR/benchmark/benchmark-benchmarkRelease.apk}

# Fail closed before the trap and before any adb call. The schedule is re-read later on fd 3.
missing=0
[ -f "$BENCH" ] || { echo "missing benchmark APK: $BENCH" >&2; missing=1; }
while read -r label build _; do
  [ -z "$label" ] && continue
  apk="$APKS_DIR/$build/android-benchmarkRelease.apk"
  [ -f "$apk" ] || { echo "missing sample APK for $label: $apk" >&2; missing=1; }
done < "$schedule"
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
while read -r label build method <&3; do
  [ -z "$label" ] && continue
  seq=$((seq + 1))
  dest="$out/$label/$method"
  [ -d "$dest" ] && { echo "skip $label $method"; continue; }
  while t=$(adb shell dumpsys battery | awk '/temperature/{print $2}'); [ "$t" -gt 300 ]; do sleep 30; done
  adb shell dumpsys window | grep -q "isKeyguardShowing=true" && { log "keyguard before $label $method"; exit 3; }
  adb shell pidof $GAPP >/dev/null && { log "google app running before $label $method"; exit 4; }
  apk="$APKS_DIR/$build/android-benchmarkRelease.apk"
  adb install -r -d "$apk" >/dev/null
  adb shell rm -rf "$OUT"; adb shell mkdir -p "$OUT"
  log "-- #$seq $label $build $method $(date +%T) batt=$t $(adb shell dumpsys thermalservice | grep -m1 'Thermal Status') sample=$(shasum -a 256 "$apk" | cut -c1-16)"
  adb shell am instrument -w -e class "dev.chrisbanes.haze.GlassProfilingBenchmark#$method" \
    -e additionalTestOutputDir "$OUT" -e androidx.benchmark.suppressErrors EMULATOR \
    "$PKG/androidx.test.runner.AndroidJUnitRunner" > "$out/instrument-$label-$method.log" 2>&1
  grep -q "OK (1 test)" "$out/instrument-$label-$method.log" || { log "instrument failed: $label $method"; exit 5; }
  mkdir -p "$dest"; adb pull "$OUT" "$dest" >/dev/null
  python3 -I - "$dest" <<'EOF'
import glob, json, sys
f = glob.glob(f"{sys.argv[1]}/**/*benchmarkData.json", recursive=True)
assert len(f) == 1, f
b = json.load(open(f[0]))["benchmarks"][0]
assert b["repeatIterations"] == 8 and len(b["sampledMetrics"]["frameDurationCpuMs"]["runs"]) == 8, "iterations"
assert len(glob.glob(f"{sys.argv[1]}/**/*.perfetto-trace", recursive=True)) == 8, "traces"
print("verified", sys.argv[1], {k: v["runs"] for k, v in b["metrics"].items() if "Count" in k})
EOF
done 3< "$schedule"
log "== done $(date +%T)"
