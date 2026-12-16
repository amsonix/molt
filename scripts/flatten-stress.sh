#!/usr/bin/env bash
# 语义差分：同一个 sample APK，关闭/开启 DEX flatten 各跑一次 StressProbe。
#
# 用法：
#   scripts/flatten-stress.sh <flatten-off.apk> <flatten-on.apk>
#
# 要求：
#   - adb 可用；
#   - 只有一个在线设备，或用 ANDROID_SERIAL 指定；
#   - 两个 APK 必须来自同一个 sample 工程，只有 DEX flatten 开关不同。
# 脚本不清空设备全局 logcat，只读取本次启动进程的 molt-stress 标签输出。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK_HOME/platform-tools/adb"
[ -x "$ADB" ] || ADB=$(command -v adb 2>/dev/null || true)

usage() {
  sed -n '2,12p' "$0"
}

[ $# -eq 2 ] || { usage; exit 2; }
OFF_APK="$1"
ON_APK="$2"
[ -f "$OFF_APK" ] && [ -f "$ON_APK" ] || { echo "missing APK input"; exit 2; }
[ -n "$ADB" ] || { echo "adb not found"; exit 2; }

if [ -n "${ANDROID_SERIAL:-}" ]; then
  SERIAL="$ANDROID_SERIAL"
  "$ADB" -s "$SERIAL" get-state 2>/dev/null | grep -q device || { echo "device $SERIAL is not online"; exit 2; }
else
  count=$("$ADB" devices | awk -F'\t' '$2 == "device" {n++} END {print n+0}')
  [ "$count" = "1" ] || { echo "expected exactly one device, or set ANDROID_SERIAL (online=$count)"; exit 2; }
  SERIAL=$("$ADB" devices | awk -F'\t' '$2 == "device" {print $1; exit}')
fi

PKG="com.example.shell.sample"
TAG="molt-stress"
OUT_DIR=$(mktemp -d "${TMPDIR:-/tmp}/molt-flatten-stress.XXXXXX")
trap 'rm -rf "$OUT_DIR"' EXIT

adbs() {
  "$ADB" -s "$SERIAL" "$@"
}

run_apk() {
  local mode="$1" apk="$2"
  adbs install -r "$apk" >/dev/null 2>&1 || { echo "[$mode] install failed"; return 1; }
  adbs shell am force-stop "$PKG" >/dev/null 2>&1 || true
  local resolved activity pid="" logs=""
  resolved=$(adbs shell cmd package resolve-activity --brief "$PKG" 2>/dev/null | tail -1 | tr -d '\r')
  activity="${resolved#*/}"
  [ -n "$activity" ] && [ "$activity" != "$resolved" ] || { echo "[$mode] launcher not resolved"; return 1; }
  adbs shell am start -W -n "$PKG/$activity" >/dev/null 2>&1 || { echo "[$mode] start failed"; return 1; }
  for _ in $(seq 1 20); do
    pid=$(adbs shell pidof "$PKG" 2>/dev/null | tr -d '\r')
    [ -n "$pid" ] && break
    sleep 1
  done
  [ -n "$pid" ] || { echo "[$mode] process did not start"; return 1; }
  for _ in $(seq 1 30); do
    logs=$(adbs logcat -d --pid="$pid" -s "$TAG" 2>/dev/null || true)
    case "$logs" in
      *"run=ok"*|*"run=error:"*) break ;;
    esac
    sleep 1
  done
  printf '%s\n' "$logs" | sed -n "s/^.*$TAG: //p" > "$OUT_DIR/$mode.txt"
  if grep -q '^run=error:' "$OUT_DIR/$mode.txt"; then
    echo "[$mode] StressProbe reported an error:"
    tail -20 "$OUT_DIR/$mode.txt"
    return 1
  fi
  if ! grep -q '^run=ok$' "$OUT_DIR/$mode.txt"; then
    echo "[$mode] no run=ok from StressProbe; captured $(wc -l < "$OUT_DIR/$mode.txt") lines"
    tail -20 "$OUT_DIR/$mode.txt"
    return 1
  fi
  echo "[$mode] $(wc -l < "$OUT_DIR/$mode.txt") stress results"
  return 0
}

run_apk off "$OFF_APK" || exit 1
run_apk on "$ON_APK" || exit 1

LC_ALL=C sort "$OUT_DIR/off.txt" > "$OUT_DIR/off.sorted"
LC_ALL=C sort "$OUT_DIR/on.txt" > "$OUT_DIR/on.sorted"
if diff -u "$OUT_DIR/off.sorted" "$OUT_DIR/on.sorted"; then
  echo "flatten stress semantic diff: OK ($(wc -l < "$OUT_DIR/off.sorted") results)"
  command -v shasum >/dev/null 2>&1 && shasum -a 256 "$OUT_DIR/off.sorted" "$OUT_DIR/on.sorted"
  exit 0
else
  echo "flatten stress semantic diff: FAILED"
  exit 1
fi
