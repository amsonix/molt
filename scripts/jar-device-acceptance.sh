#!/usr/bin/env bash
# JAR 通道真机验收：把 sample/jvm 产出的混淆 jar 放进一个 Android 宿主 APK，
# 装真机跑，看它有没有在 ART 上正确解出加密字符串、且改名后的类引用可用。
#
# 验什么（宿主 sample/jvm-consumer/MainActivity）：
#   1. class rename → 宿主调用改名后的 Xf3.greeting()（原名 SecretFixture），DEX 侧引用同步
#   2. string decrypt → greeting() 返回经 molt.jvm.StringFog.d() 解密的明文
#   宿主不应用 molt（避免双层混淆），只作为"Android 容器"验证 jar 产物在 javac/D8/ART 下能跑。
#
# 用法：scripts/jar-device-acceptance.sh    （无设备时退出 3 = 跳过，不假装通过）
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="com.example.jarhost"
APK="$ROOT/sample/jvm-consumer/build/outputs/apk/debug/jvm-consumer-debug.apk"

fail() { printf '  \033[31m✗\033[0m %s\n' "$1"; exit 1; }
ok()   { printf '  \033[32m✓\033[0m %s\n' "$1"; }
skip() { printf '  \033[33m-\033[0m %s\n' "$1"; exit 3; }

adb_retry() {
  local attempts="$1"; shift
  local delay=1 out="" i
  for i in $(seq 1 "$attempts"); do
    out=$("$@" 2>&1 || true)
    case "$out" in
      ""|*"error: "*|*"device offline"*|*"no devices"*|*"did not report Success"*)
        if [ "$i" -lt "$attempts" ]; then
          printf '  （adb 第 %s 次失败，%ss 后重试）\n' "$i" "$delay" >&2
          sleep "$delay"; delay=$((delay * 2)); continue
        fi ;;
      *) printf '%s' "$out"; return 0 ;;
    esac
  done
  printf '%s' "$out"; return 1
}

SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK_HOME/platform-tools/adb"
[ -x "$ADB" ] || ADB=$(command -v adb 2>/dev/null || true)
[ -n "$ADB" ] || skip "找不到 adb"

online=$("$ADB" devices | awk -F'\t' '$2 == "device" {print $1}' | head -1)
[ -n "$online" ] || skip "没有已连接的设备/模拟器"
ok "设备：$online"
[ -f "$APK" ] || skip "找不到宿主 APK（先跑 :jvm-consumer:assembleDebug）"
ok "APK：$(basename "$APK")"

echo "== JAR 通道真机验收 =="
adb_retry 3 "$ADB" install -r -d "$APK" >/dev/null 2>&1 || fail "宿主 APK 安装失败"
adb_retry 3 "$ADB" logcat -c >/dev/null 2>&1 || true
start_out=$(adb_retry 3 "$ADB" shell am start -n "$PKG/.MainActivity") || fail "启动宿主失败"

log=""
deadline=$((SECONDS + 45))
while [ "$SECONDS" -lt "$deadline" ]; do
  sleep 1
  log=$(adb_retry 2 "$ADB" logcat -d -s molt-jar-accept 2>/dev/null || true)
  case "$log" in *greeting=*|*error=*) break ;; esac
  crash_now=$(adb_retry 2 "$ADB" logcat -d -b crash 2>/dev/null || true)
  case "$crash_now" in *FATAL*) break ;; esac
done

case "$log" in
  *"greeting=hello-molt-jar-channel-secret:positive"*)
    ok "改名后的 Xf3 可调用 + 加密字符串在真机解出明文"
    ;;
  *"greeting="*)
    fail "解出的字符串不符预期：$log"
    ;;
  *"error="*)
    fail "宿主调用异常：$log"
    ;;
  *)
    printf '    start >>>\n%s\n' "$start_out" | sed 's/^/      /'
    printf '    log >>>\n%s\n' "$log" | sed 's/^/      /'
    fail "没有拿到 molt-jar-accept 日志"
    ;;
esac

# 清理：卸载宿主，避免污染其它验收
"$ADB" uninstall "$PKG" >/dev/null 2>&1 || true
echo "  通过：JAR 通道产物被 Android 宿主引用后，改名引用与字符串解密在真机 ART 上都成立。"
