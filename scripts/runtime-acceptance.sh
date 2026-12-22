#!/usr/bin/env bash
# library 整包通道的真机验收（B 通道）：装宿主 APK，启动它，看它有没有按预期落地。
#
# 验什么（宿主 MainActivity 由 scripts/regression.sh --consumer 生成）：
#   1. keep-resource  → AAR 里 keep.xml 保住的资源名，运行时按名仍能查到
#   2. sdk-component  → AAR 声明的组件（名字可能已被改）能被找到并启动
#   3. provider       → AAR 里的 ContentProvider（加密 asset 解密入口）在进程启动时
#                       被系统自动实例化；它挂了就是"一启动就崩"，这里会看到 FATAL
#
# 用法：
#   scripts/runtime-acceptance.sh                     # 用回归生成的宿主 debug 包
#   scripts/runtime-acceptance.sh --release           # 用宿主 release 包（开 R8，验 consumer rules）
#   scripts/runtime-acceptance.sh --apk <path>        # 指定 APK
#   scripts/runtime-acceptance.sh --keep              # 不卸载
#   ANDROID_SERIAL=<serial> scripts/runtime-acceptance.sh  # 多设备时固定目标；未设置才选首台
#
# 无设备时**明确跳过**（退出 3），打印原因，不假装通过。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
HOST="${TMPDIR:-/tmp}/molt-consumer"
PKG="com.host.app"
APK=""
KEEP=0

MODE="aar"
while [ $# -gt 0 ]; do
  case "$1" in
    --app) MODE="app"; APK="$ROOT/sample/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"; PKG="com.example.shell.sample"; shift ;;
    --release) MODE="aar"; APK=$(ls "$HOST"/app/build/outputs/apk/release/*.apk 2>/dev/null | head -1); shift ;;
    --apk) APK="$2"; shift 2 ;;
    --keep) KEEP=1; shift ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "unknown arg: $1"; exit 2 ;;
  esac
done

fail() { printf '  \033[31m✗\033[0m %s\n' "$1"; exit 1; }
ok()   { printf '  \033[32m✓\033[0m %s\n' "$1"; }
skip() { printf '  \033[33m-\033[0m %s\n' "$1"; exit 3; }   # 3 = 跳过（不是通过）

# 模拟器刚起来时 adb 会随机失败（workflow 自己写了"软件模拟下 adb 操作随机失败"）。
# 所有设备操作都走这里：失败/空输出重试，指数退避。
# 用法：adb_retry <次数> <命令...>
adb_retry() {
  local attempts="$1"; shift
  local delay=1
  local out=""
  local i
  for i in $(seq 1 "$attempts"); do
    out=$("$@" 2>&1 || true)
    case "$out" in
      ""|*"error: "*|*"device offline"*|*"no devices"*|*"did not report Success"*)
        if [ "$i" -lt "$attempts" ]; then
          # 注意发给 stderr：这个函数的结果会被 command substitution 捕获，
          # 重试提示若走 stdout 会污染输出（曾导致 "error: ..." 和 "Success" 混在一起）
          printf '  （adb 第 %s 次失败，%ss 后重试：%s）\n' "$i" "$delay" "$(printf '%s' "$out" | head -1)" >&2
          sleep "$delay"
          delay=$((delay * 2))
          continue
        fi
        ;;
      *) printf '%s' "$out"; return 0 ;;
    esac
  done
  printf '%s' "$out"
  return 1
}

SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$SDK_HOME/platform-tools/adb"
[ -x "$ADB" ] || ADB=$(command -v adb 2>/dev/null || true)
[ -n "$ADB" ] || skip "找不到 adb（设置 ANDROID_HOME 或把 platform-tools 放进 PATH）"

if [ -n "${ANDROID_SERIAL:-}" ]; then
  online="$ANDROID_SERIAL"
else
  online=$("$ADB" devices | awk -F'\t' '$2 == "device" {print $1}' | head -1)
fi
[ -n "$online" ] || skip "没有已连接的设备/模拟器（adb devices 为空）"
# Pin every following adb call to the same device. Choosing the first adb entry only
# for the display line while ANDROID_SERIAL points at another device is misleading and
# makes multi-device M1/M4/M5/M8 runs nondeterministic.
export ANDROID_SERIAL="$online"
ok "设备：$online"

if [ -z "$APK" ]; then
  for candidate in \
    "$HOST/app/build/outputs/apk/debug/app-debug.apk" \
    $(ls "$HOST"/app/build/outputs/apk/release/*.apk 2>/dev/null | head -1); do
    [ -f "$candidate" ] && APK="$candidate" && break
  done
fi
[ -n "$APK" ] && [ -f "$APK" ] || skip "找不到宿主 APK（先跑 scripts/regression.sh --consumer）"
ok "APK：$(basename "$APK")（$(wc -c < "$APK" | tr -d ' ') bytes）"

crash_now=""
echo "== ${MODE} 通道真机验收 =="

# 清**所有** buffer：只清 main 时，crash buffer 里上一次的 FATAL 会被当成这次的失败，
# 表现为"刚启动就判崩"（真机上就先踩了：crash buffer 还留着上一轮 VerifyError）
"$ADB" logcat -b all -c >/dev/null 2>&1 || "$ADB" logcat -c >/dev/null 2>&1
install_out=$(adb_retry 3 "$ADB" install -r "$APK") || true
case "$install_out" in
  *Success*) ok "安装成功" ;;
  *) printf '%s\n' "$install_out" | sed 's/^/    /'; fail "安装失败（已重试 3 次）" ;;
esac

# 全类 ART verify：Success 是硬性门槛。注意它可能容忍 soft failure
# （实测出现过返回 Success 但运行期 VerifyError），所以启动后还要扫验证器日志。
verify_out=$(adb_retry 3 "$ADB" shell cmd package compile -m verify -f "$PKG") || true
case "$verify_out" in
  *Success*) ok "ART 全类 verify 通过" ;;
  *)
    printf '%s\n' "$verify_out" | sed 's/^/    /'
    fail "ART 全类 verify 失败（见上方输出）"
    ;;
esac

# 清掉旧进程，确保这次看到的是新启动
adb_retry 2 "$ADB" shell am force-stop "$PKG" >/dev/null 2>&1 || true

# launcher 名不能硬编码：app 通道开了组件改名后 MainActivity 会变成 e1.pc3 之类的短名。
# 从设备侧解析（真机上第一次跑就是栽在这：Error type 3, Activity class ... does not exist）。
resolved=$(adb_retry 2 "$ADB" shell cmd package resolve-activity --brief "$PKG" 2>/dev/null | tail -1 | tr -d '\r')
activity="${resolved#*/}"
if [ -z "$activity" ] || [ "$activity" = "$resolved" ]; then
  activity=".MainActivity"
fi
ok "launcher: $activity"
start_out=$(adb_retry 3 "$ADB" shell am start -W -n "$PKG/$activity") || true

# 轮询到出现期望标记为止（最长 45 秒）；一旦看到 FATAL 立刻停止等待，别白等。
log=""
deadline=$((SECONDS + 45))
while [ "$SECONDS" -lt "$deadline" ]; do
  sleep 1
  log=$(adb_retry 2 "$ADB" logcat -d -s molt-acceptance 2>/dev/null || true)
  crash_now=$(adb_retry 2 "$ADB" logcat -d -b crash 2>/dev/null || true)
  # 等到"最后那条断言"出现为止。之前用 `*sdk-*` 判停，而 `sdk-component=` 就含 `sdk-`，
  # 于是启动主组件的那行日志还没刷出来就提前退出了（真机上表现为误报"组件启动失败"）。
  if [ "$MODE" = "aar" ]; then
    case "$log" in
      *sdk-start=*) break ;;
    esac
  else
    # app 通道最后一条断言是两参 res/raw 解密（MainActivity 在 SPI 之后打 rawtyped=...）。
    case "$log" in
      *rawtyped=*|*spi=FAILED*) break ;;
    esac
  fi
  case "$crash_now" in
    *FATAL*) break ;;   # 已经崩了，再等也没用
  esac
done

crash=$(adb_retry 2 "$ADB" logcat -d -b crash 2>/dev/null || true)
pid=$(adb_retry 2 "$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r' || true)

diagnostic() {
  echo "    start >>>"
  printf '%s\n' "$start_out" | sed 's/^/      /'
  echo "    molt-acceptance >>>"
  printf '%s\n' "$log" | sed 's/^/      /'
  echo "    crash >>>"
  printf '%s\n' "$crash" | sed 's/^/      /'
  echo "    pid=$pid"
}

if [ "$MODE" = "aar" ]; then
  case "$log" in
    *keep-resource=ok*) ok "keep 资源在运行时按名可查（keep-resource=ok）" ;;
    *keep-resource=*)   diagnostic; fail "keep 资源查到了但读不出来（keep-resource=not-found）" ;;
    *)                  diagnostic; fail "宿主没有输出 keep-resource，可能启动即崩（见 crash）" ;;
  esac
fi

if [ "$MODE" = "aar" ]; then
  case "$log" in
    *sdk-start=ok*) ok "AAR 里改名后的组件可被实例化（sdk-start=ok）" ;;
    *sdk-component=not-found*) diagnostic; fail "合并后的 manifest 里找不到 AAR 组件" ;;
    *) diagnostic; fail "AAR 组件启动失败（见 crash）" ;;
  esac
else
  # app 通道：反射入口与 ServiceLoader 入口都必须活下来（只能靠 keep 规则）
  case "$log" in
    *reflect=ok:reflective-entry-ok*) ok "反射入口可用（Class.forName + invoke）" ;;
    *reflect=FAILED*) diagnostic; fail "反射入口失效（ClassNotFoundException / 方法找不到）" ;;
    *) diagnostic; fail "没有反射入口的日志，可能启动即崩" ;;
  esac
  case "$log" in
    *spi=ok:*) ok "ServiceLoader 入口可用" ;;
    *spi=FAILED*) diagnostic; fail "ServiceLoader 找不到实现（META-INF/services 里的名字被改或实现被删）" ;;
    *) diagnostic; fail "没有 SPI 的日志" ;;
  esac
  # flatten 夹具：被 keep 的方法必然进平坦化，固定输入 → 固定期望。
  case "$log" in
    *flatprobe=ok*) ok "flatten 夹具语义不变（flatprobe=ok）" ;;
    *flatprobe=bad*) diagnostic; fail "flatten 夹具语义被改坏（flatprobe=bad）" ;;
    *) diagnostic; fail "没有 flatprobe 探针日志" ;;
  esac
  # dex 层平坦化：固定输入 → 固定期望，语义必须与未平坦化一致。
  case "$log" in
    *flatsem=ok*) ok "dex 平坦化后语义不变（flatsem=ok）" ;;
    *flatsem=bad*) diagnostic; fail "dex 平坦化改变了语义（flatsem=bad）" ;;
    *) diagnostic; fail "没有 flatsem 探针日志" ;;
  esac

  # 运行时按名查找的资源：getIdentifier("app_name") 必须找得到（资源名没被改掉）。
  case "$log" in
    *lookup=ok*) ok "getIdentifier 常量资源名被保留（lookup=ok）" ;;
    *lookup=zero*) diagnostic; fail "getIdentifier 返回 0——资源名被改而扫描器没保留它" ;;
  esac
  case "$log" in
    *lookupfull=ok*) ok "getIdentifier 全限定名形态也保留了资源名（lookupfull=ok）" ;;
    *lookupfull=zero*) diagnostic; fail "全限定 getIdentifier 返回 0——package:type/name 解析没有保留资源名" ;;
    *) diagnostic; fail "没有全限定 getIdentifier 探针日志" ;;
  esac

  # ConstantValue 通道：static final String 的初值在构建期被换成密文，<clinit> 里还原。
  # 反射读回来必须是明文——这是唯一能证明"ART 上真的解开了"的断言。
  # ChaCha20 解密成本：每次 d() 的 ns。没有阈值断言（设备差异），只要求报出来。
  case "$log" in
    *fogbench=*) ok "解密单次成本已测（$(printf '%s' "$log" | grep -o 'fogbench=[0-9]*ns' | tail -1)）" ;;
    *) diagnostic; fail "没有解密成本基准日志（fogbench=）" ;;
  esac
  # per-site key：同明文命中 perSitePatterns 的多个站点各自解密，运行时语义必须一致。
  case "$log" in
    *perseite=ok*) ok "per-site key 站点解密正确（perseite=ok）" ;;
    *perseite=bad*) diagnostic; fail "per-site key 站点解密结果不对（perseite=bad）" ;;
    *) diagnostic; fail "没有 per-site 探针日志（PerSiteFixture 是否被 keep？）" ;;
  esac
  case "$log" in
    *const=ok:constant-field-value-24680*) ok "static final String 初值在真机解回明文（const=ok）" ;;
    *const=bad:*) diagnostic; fail "字段读到了但内容不对——<clinit> 还原没生效（const=bad）" ;;
    *const=error:*) diagnostic; fail "反射读字段失败（字段被删或 <clinit> 抛异常）" ;;
    *) diagnostic; fail "没有 ConstantValue 探针日志" ;;
  esac
  # res/raw：产物里是密文，运行时必须经 RawAssets 还原成明文。
  case "$log" in
    *raw=ok:*) ok "res/raw 密文在真机还原为明文（raw=ok）" ;;
    *raw=bad:*) diagnostic; fail "res/raw 读到了但内容不对（raw=bad）" ;;
    *raw=error:StackOverflowError*) diagnostic; fail "RawAssets 自递归（StackOverflowError）——调用点改写漏了 helper 自身" ;;
    *raw=error:*) diagnostic; fail "res/raw 解密/读取失败（见 molt-acceptance）" ;;
    *) diagnostic; fail "没有 res/raw 探针日志（MainActivity 是否还在读 R.raw.molt_raw_probe？）" ;;
  esac
  # res/raw 两参 TypedValue 形态：framework 填值 + 解密路径都必须工作。
  case "$log" in
    *rawtyped=ok:*) ok "res/raw TypedValue 形态在真机还原为明文（rawtyped=ok）" ;;
    *rawtyped=error:StackOverflowError*) diagnostic; fail "TypedValue helper 自递归（StackOverflowError）" ;;
    *rawtyped=error:*) diagnostic; fail "res/raw TypedValue 形态解密/读取失败（见 molt-acceptance）" ;;
    *) diagnostic; fail "没有 TypedValue raw 探针日志（MainActivity 两参读取是否被回退）" ;;
  esac
fi

if printf '%s' "$crash" | grep -q "FATAL"; then
  diagnostic
  fail "启动过程出现 FATAL（ContentProvider 或组件实例化失败）"
fi
ok "无 FATAL 崩溃"

[ -n "$pid" ] || { diagnostic; fail "进程已退出"; }
ok "进程存活（pid=${pid}）"

# 运行期验证器日志：compile -m verify 会漏掉 soft failure，这里补最后一道。
# 只看本进程：模拟器上系统组件也会打 Rejecting class/VerifyError，全局扫描会误报。
verifier_errors=$(adb_retry 2 "$ADB" logcat -d --pid="$pid" 2>/dev/null \
  | grep -E "Rejecting class|VerifyError|failed to verify|Imprecise Constant|not instance of|unexpected as arg" \
  | head -5)
if [ -n "$verifier_errors" ]; then
  printf '%s\n' "$verifier_errors" | sed 's/^/    /'
  fail "运行期出现 ART 验证失败（compile -m verify 未捕获）"
fi
ok "运行期无 ART 验证失败日志"

if [ "$KEEP" = "1" ]; then
  printf '  （--keep：保留已安装的包）\n'
else
  "$ADB" uninstall "$PKG" >/dev/null 2>&1
fi

echo
if [ "$MODE" = "aar" ]; then
  echo "  通过：AAR 通道在真机上的三段（keep 资源 / 改名组件 / provider 初始化）都成立。"
else
  echo "  通过：app 通道在真机上的反射入口 / ServiceLoader 入口 / res/raw 解密都活下来了。"
fi
