#!/usr/bin/env bash
# M1-M8 external-project acceptance runner.
#
# M1-M5, M7 and M8 need an app, real devices or a benchmark outside the default CI.
# The project has to be Molt-enabled already. This script only uses values supplied by
# the caller, never hard-codes a project/package name, a device serial or a credential,
# and its stdout summary never includes those values. Raw child-process logs may contain
# them; keep MOLT_M_OUT local and do not commit it.
#
# Usage:
#   MOLT_M_PROJECT=/path/to/android-project \
#   MOLT_M_VARIANT=googleRelease \
#   MOLT_M_GRADLE_ARGS='-PfullFlag=true -PotherFlag=true' \
#   MOLT_M_APK=/path/to/app-release.apk \
#   MOLT_M_AAB=/path/to/app-release.aab \
#   MOLT_M_DEVICE_A=<adb-serial> MOLT_M_DEVICE_B=<adb-serial> \
#   MOLT_M_OUT=build/reports/m-acceptance \
#   ./scripts/m-acceptance.sh [all|m1,m2,m3,m4,m5,m7,m8]
#
# "all" runs M1-M5, M7 and M8; M6 is a release-window step and is not run here.
#
# Notes:
#  - M2 verifies that the Crashlytics upload task ran in the build log and that
#    merged mapping was produced. The Firebase console readback is an external
#    manual confirmation and is not claimed by this script.
#  - M6 (Maven Central + Portal release) requires credentials, a push/tag and a
#    Portal click. It is deliberately not part of this local runner.
#  - M8 uses the repository's app runtime harness (the app-channel fixture).
#    Use scripts/runtime-acceptance.sh directly if you only want that one check.
#  - M4/M5 label device A as the first-execution device and device B as the second
#    Android version / vendor-ROM device. Their API levels are recorded, not serials.
#
# Environment:
#   MOLT_M_OUT          output directory (default: build/reports/m-acceptance)
#   MOLT_M_SKIP_BUILD   1 = reuse MOLT_M_BUILD_LOG and the existing APK/AAB
#   MOLT_M_BUILD_LOG    optional pre-existing combined build log (used with MOLT_M_SKIP_BUILD=1)
#   MOLT_M_BUILD_TASKS  optional Gradle task list (default: :app:assemble<Variant> :app:bundle<Variant>)
#   MOLT_M_MAPPING      optional path to the merged mapping file
#   MOLT_M_SAMPLES      cold-start samples per compile filter for M1 (default: 10)

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${MOLT_M_OUT:-$ROOT/build/reports/m-acceptance}"
mkdir -p "$OUT"
PHASES="${1:-all}"
case "$PHASES" in -h|--help) awk 'NR>1 && /^set -uo/{exit} {print}' "$0"; exit 0 ;; esac

SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK_HOME/platform-tools/adb"
[ -x "$ADB" ] || ADB=$(command -v adb 2>/dev/null || true)

PASS=0
FAIL=0
SKIP=0
: > "$OUT/summary.txt"

say() { printf '%s\n' "$*"; }
ok() { PASS=$((PASS + 1)); say "PASS  $*"; printf 'PASS  %s\n' "$*" >> "$OUT/summary.txt"; }
bad() { FAIL=$((FAIL + 1)); say "FAIL  $*"; printf 'FAIL  %s\n' "$*" >> "$OUT/summary.txt"; }
skip() { SKIP=$((SKIP + 1)); say "SKIP  $*"; printf 'SKIP  %s\n' "$*" >> "$OUT/summary.txt"; }
has_phase() { [ "$PHASES" = all ] || case ",$PHASES," in *",$1,"*) return 0 ;; *) return 1 ;; esac; }
need() {
  local name="$1"
  if [ -z "${!name:-}" ]; then
    say "missing required environment variable: $name" >&2
    exit 2
  fi
}

# ---------------------------------------------------------------------------
# M3: build both app artifacts. The project must already have Molt applied.
# ---------------------------------------------------------------------------
if has_phase m3; then
  need MOLT_M_APK
  need MOLT_M_AAB
  BUILD_LOG="$OUT/m3-build.log"
  if [ "${MOLT_M_SKIP_BUILD:-0}" = 1 ]; then
    need MOLT_M_BUILD_LOG
    BUILD_LOG="$MOLT_M_BUILD_LOG"
  else
    need MOLT_M_PROJECT
    need MOLT_M_VARIANT
    tasks="${MOLT_M_BUILD_TASKS:-:app:assemble${MOLT_M_VARIANT} :app:bundle${MOLT_M_VARIANT}}"
    # MOLT_M_GRADLE_ARGS is a conventional whitespace-separated argument list.
    # Callers must not put secrets in it; Gradle's configuration cache masks values.
    read -r -a extra <<< "${MOLT_M_GRADLE_ARGS:-}"
    (cd "$MOLT_M_PROJECT" && ./gradlew $tasks "${extra[@]}") > "$BUILD_LOG" 2>&1
    build_rc=$?
    if [ "$build_rc" -ne 0 ]; then
      bad "M3 build failed (see m3-build.log)"
    fi
  fi

  if [ -s "$BUILD_LOG" ] && grep -qa 'BUILD SUCCESSFUL' "$BUILD_LOG" \
      && grep -qa 'moltObfuscateTransformApk' "$BUILD_LOG" \
      && grep -qa 'moltObfuscateTransformBundle' "$BUILD_LOG" \
      && [ -s "$MOLT_M_APK" ] && [ -s "$MOLT_M_AAB" ]; then
    ok "M3 external-project APK+AAB build: BUILD SUCCESSFUL; $(wc -c < "$MOLT_M_APK" | tr -d ' ') B APK, $(wc -c < "$MOLT_M_AAB" | tr -d ' ') B AAB"
  else
    bad "M3 expected BUILD SUCCESSFUL, both Molt transforms and two non-empty artifacts"
  fi
fi

# ---------------------------------------------------------------------------
# M2: merged mapping upload hook, judged from the M3 build log.
# ---------------------------------------------------------------------------
if has_phase m2; then
  if [ -z "${BUILD_LOG:-}" ] || [ ! -s "${BUILD_LOG:-}" ]; then
    skip "M2 needs the M3 build log (run the m3 phase or pass MOLT_M_BUILD_LOG)"
  elif grep -qaE '> Task .*uploadCrashlyticsMappingFile' "$BUILD_LOG" \
      && grep -qa 'moltObfuscateMergeMapping' "$BUILD_LOG"; then
    if [ -n "${MOLT_M_MAPPING:-}" ]; then
      if [ -s "$MOLT_M_MAPPING" ]; then
        ok "M2 Crashlytics upload task ran; merged mapping exists ($(wc -c < "$MOLT_M_MAPPING" | tr -d ' ') B); console readback is external/manual"
      else
        bad "M2 merged mapping path is missing or empty"
      fi
    else
      ok "M2 Crashlytics upload task ran after mapping merge; console readback is external/manual"
    fi
  else
    skip "M2 no Crashlytics upload task in this build (project has no Crashlytics hook)"
  fi
fi

need MOLT_M_APK

if [ -z "${ADB:-}" ] || [ ! -x "$ADB" ]; then
  say "missing adb: set ANDROID_HOME/ANDROID_SDK_ROOT" >&2
  exit 2
fi

# APK package id is needed for install/start/M1; never print it.
APK_BADGING="$(ls -d "$SDK_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -1)aapt2"
if [ -x "$APK_BADGING" ]; then
  PKG=$("$APK_BADGING" dump badging "$MOLT_M_APK" 2>/dev/null |
    sed -n "s/^package: name='\\([^']*\\)'.*/\\1/p" | head -1)
else
  PKG=""
fi
[ -n "$PKG" ] || { say "cannot derive package id from APK (aapt2 missing or bad APK)" >&2; exit 2; }

device_serial() {
  case "$1" in
    A) printf '%s' "${MOLT_M_DEVICE_A:-}" ;;
    B) printf '%s' "${MOLT_M_DEVICE_B:-}" ;;
  esac
}

device_label() {
  local serial="$1" label="$2"
  local api release
  api=$("$ADB" -s "$serial" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')
  release=$("$ADB" -s "$serial" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')
  printf '%s (Android %s / API %s)' "$label" "${release:-?}" "${api:-?}"
}

# ---------------------------------------------------------------------------
# M4/M5: install the external-project artifact and cold-start it on each
# device. M4 = device B (second Android version/vendor ROM), M5 = device A.
# ---------------------------------------------------------------------------
smoke_device() {
  local label="$1" serial="$2"
  local log="$OUT/smoke-$label.log"
  local install item
  item=M5; [ "$label" = B ] && item=M4
  install=$("$ADB" -s "$serial" install -r -t "$MOLT_M_APK" 2>&1)
  if ! printf '%s\n' "$install" | grep -qa 'Success'; then
    bad "$item install on $(device_label "$serial" "$label")"
    printf '%s\n' "$install" > "$log"
    return
  fi
  "$ADB" -s "$serial" logcat -b all -c >/dev/null 2>&1 || true
  "$ADB" -s "$serial" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 1
  local start resolved pid crash top
  start=$("$ADB" -s "$serial" shell am start -W -n "$("$ADB" -s "$serial" shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')" 2>&1)
  sleep 2
  pid=$("$ADB" -s "$serial" shell pidof "$PKG" 2>/dev/null | tr -d '\r' | tr ' ' '\n' | head -1)
  crash=$("$ADB" -s "$serial" logcat -d -b crash 2>/dev/null | grep -acE 'FATAL EXCEPTION|VerifyError' || true)
  top=$("$ADB" -s "$serial" shell dumpsys activity activities 2>/dev/null | grep -a 'topResumedActivity' | head -1)
  {
    printf 'device=%s\n' "$(device_label "$serial" "$label")"
    printf '%s\n' "$start"
    printf 'pid=%s\n' "${pid:-missing}"
    printf 'crash_buffer_matches=%s\n' "$crash"
    printf '%s\n' "$top"
  } > "$log"
  if printf '%s\n' "$start" | grep -qa 'Status: ok' \
      && [ -n "$pid" ] && [ "$crash" = 0 ]; then
    if [ "$label" = A ]; then
      ok "M5 cold-start on $(device_label "$serial" "$label"): ok, pid alive, no FATAL/VerifyError"
    else
      ok "M4 cold-start on $(device_label "$serial" "$label"): ok, pid alive, no FATAL/VerifyError"
    fi
  else
    bad "$item device launch on $(device_label "$serial" "$label") (see smoke-$label.log)"
  fi
}

if has_phase m4 || has_phase m5; then
  if [ -z "${MOLT_M_DEVICE_A:-}" ] || [ -z "${MOLT_M_DEVICE_B:-}" ]; then
    skip "M4/M5 need both MOLT_M_DEVICE_A and MOLT_M_DEVICE_B"
  else
    has_phase m5 && smoke_device A "$MOLT_M_DEVICE_A"
    has_phase m4 && smoke_device B "$MOLT_M_DEVICE_B"
  fi
fi

# ---------------------------------------------------------------------------
# M1: baseline-profile benefit on device A. Same-build three compile filters;
# 10 cold starts per filter by default.
# ---------------------------------------------------------------------------
median() {
  sort -n "$1" | awk '{a[NR]=$1} END {if (NR==0) print "NaN"; else if (NR%2) print a[(NR+1)/2]; else printf "%.1f", (a[NR/2]+a[NR/2+1])/2}'
}

run_m1_device() {
  local label="$1" serial="$2"
  local base="$OUT/m1-$label"
  local act orig_anim n i f tt values warm
  act=$("$ADB" -s "$serial" shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')
  [ -n "$act" ] || { bad "M1 no launcher for the external-project package"; return; }
  orig_anim="$base.anim-before.txt"
  : > "$orig_anim"
  for k in window_animation_scale transition_animation_scale animator_duration_scale; do
    "$ADB" -s "$serial" shell settings get global "$k" | tr -d '\r' >> "$orig_anim"
    "$ADB" -s "$serial" shell settings put global "$k" 0
  done
  n="${MOLT_M_SAMPLES:-10}"
  for f in verify speed-profile speed; do
    "$ADB" -s "$serial" shell cmd package compile -m "$f" -f "$PKG" > "$base.compile-$f.log" 2>&1
    values="$base.$f.txt"
    : > "$values"
    for i in $(seq 1 "$n"); do
      "$ADB" -s "$serial" shell am force-stop "$PKG" >/dev/null 2>&1
      sleep 1
      tt=$("$ADB" -s "$serial" shell am start -W -n "$act" 2>&1 | awk '/TotalTime:/{print $2}' | tail -1)
      printf '%s\n' "$tt" >> "$values"
      sleep 1
    done
  done
  # Restore the three animation globals.
  i=0
  for k in window_animation_scale transition_animation_scale animator_duration_scale; do
    i=$((i + 1))
    v=$(sed -n "${i}p" "$orig_anim")
    [ -n "$v" ] && "$ADB" -s "$serial" shell settings put global "$k" "$v" || true
  done
  local vv vp vs
  vv=$(median "$base.verify.txt")
  vp=$(median "$base.speed-profile.txt")
  vs=$(median "$base.speed.txt")
  local delta
  delta=$(awk -v a="$vv" -v b="$vp" 'BEGIN { if (a > 0) printf "%.2f", (b-a)*100/a; else print "NaN" }')
  if awk -v a="$vv" -v b="$vp" 'BEGIN { exit !(b > 0 && b < a) }'; then
    ok "M1 $(device_label "$serial" "$label"): verify ${vv} ms -> speed-profile ${vp} ms (${delta}%), speed ${vs} ms"
  else
    bad "M1 $(device_label "$serial" "$label"): speed-profile did not improve over verify (${vv} / ${vp} / ${vs} ms)"
  fi
}

if has_phase m1; then
  if [ -z "${MOLT_M_DEVICE_A:-}" ]; then
    skip "M1 needs MOLT_M_DEVICE_A"
  else
    run_m1_device A "$MOLT_M_DEVICE_A"
  fi
fi

# ---------------------------------------------------------------------------
# M7: jadx CFG cost on the sample (reuses the repository's existing harness).
# ---------------------------------------------------------------------------
if has_phase m7; then
  "$ROOT/scripts/bench-control-flow.sh" --jadx > "$OUT/m7-bench.log" 2>&1
  if [ $? -eq 0 ] && grep -qa 'PASS:' "$OUT/m7-bench.log"; then
    ok "M7 jadx CFG benchmark PASS (see m7-bench.log)"
  else
    bad "M7 jadx CFG benchmark failed (see m7-bench.log)"
  fi
fi

# ---------------------------------------------------------------------------
# M8: app-channel runtime fixture on both devices; flatten/raw/reflection/SPI.
# ---------------------------------------------------------------------------
if has_phase m8; then
  if [ -z "${MOLT_M_DEVICE_A:-}" ] || [ -z "${MOLT_M_DEVICE_B:-}" ]; then
    skip "M8 needs MOLT_M_DEVICE_A and MOLT_M_DEVICE_B"
  else
    M8_APK="$ROOT/sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
    if [ ! -s "$M8_APK" ]; then
      skip "M8 needs the sample app APK (run the m7 phase first)"
    else
      for label in A B; do
        serial="$(device_serial "$label")"
        ANDROID_SERIAL="$serial" "$ROOT/scripts/runtime-acceptance.sh" --app > "$OUT/m8-$label.log" 2>&1
        rc=$?
        if [ "$rc" -eq 0 ] && grep -qa 'flatprobe=ok' "$OUT/m8-$label.log" \
            && grep -qa 'flatsem=ok' "$OUT/m8-$label.log" \
            && grep -qa 'raw=ok' "$OUT/m8-$label.log" \
            && grep -qa '无 FATAL 崩溃' "$OUT/m8-$label.log"; then
          ok "M8 $(device_label "$serial" "$label"): runtime-app PASS (flatprobe/flatsem/raw=ok, no FATAL)"
        else
          bad "M8 $(device_label "$serial" "$label"): runtime-app failed (see m8-$label.log)"
        fi
      done
    fi
  fi
fi

if [ "$PHASES" != all ] && has_phase m6; then
  skip "M6: requires external Maven Central credentials, a pushed tag and a Portal click; not runnable locally"
fi

say ""
say "M-class result: $PASS passed, $FAIL failed, $SKIP skipped"
printf 'TOTAL pass=%s fail=%s skip=%s\n' "$PASS" "$FAIL" "$SKIP" >> "$OUT/summary.txt"
[ "$FAIL" -eq 0 ] || exit 1
[ "$SKIP" -eq 0 ] || exit 3
exit 0
