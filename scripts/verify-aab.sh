#!/usr/bin/env bash
# AAB 往返验证：把转换后的 AAB 用 bundletool 还原成 APK。
#
# 为什么需要它：AAB 是 Play 的交付格式。资源名混淆改的是 `resources.pb`，
# 一旦改坏（漏改引用、名字对不上），在 Play 端生成 APK 时会失败——但那一步发生在
# Google 侧，本地看不到。这里用 bundletool 在本地重放同一步：
#   AAB → build-apks → APK
# 能还原成功，就说明混淆后的 bundle 是自洽的。
#
# 依赖：本机 Gradle 缓存里的 bundletool（AGP 自己带）+ SDK 的 aapt2。
# 都找不到时**明确跳过**，不假装通过。
#
# 用法：scripts/verify-aab.sh
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SAMPLE="$ROOT/sample"
GRADLEW="$ROOT/gradlew"
WORK="${TMPDIR:-/tmp}/molt-verify-aab.$$"
AAB="$SAMPLE/app/build/outputs/bundle/googleRelease/app-google-release.aab"
SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"

cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT
mkdir -p "$WORK"

fail() { printf '  \033[31m✗\033[0m %s\n' "$1"; exit 1; }
ok()   { printf '  \033[32m✓\033[0m %s\n' "$1"; }
skip() { printf '  \033[33m-\033[0m %s\n' "$1"; exit 3; }   # 3 = 跳过（不是通过）

echo "== AAB 往返验证（bundletool build-apks）=="

[ -f "$AAB" ] || fail "缺少 AAB：${AAB}（先跑 :app:bundleGoogleRelease）"

# ---- 1.6 AAB 断言：自检报告 + 两条加密通道在 bundle 的 dex 里真的生效 ----
REPORT="$SAMPLE/app/build/intermediates/molt-strenc/googleRelease/string-gate-report-aab.txt"
[ -f "$REPORT" ] || fail "缺少 AAB 自检报告：${REPORT}"
if grep -q '^status=FAIL$' "$REPORT"; then
  fail "AAB 自检报告是 FAIL：${REPORT}"
fi
grep -q '^status=PASS' "$REPORT" || fail "AAB 自检报告没有 PASS 状态：${REPORT}"
ok "AAB 自检报告 status=PASS（$(grep -m1 '^gate=' "$REPORT")）"
: > "$WORK/aab-dex.bin"
DEX_ENTRIES=$(unzip -Z1 "$AAB" 2>/dev/null | grep -E '^base/dex/classes[0-9]*\.dex$' || true)
[ -n "$DEX_ENTRIES" ] || fail "AAB 里找不到 base/dex/classes*.dex"
while IFS= read -r entry; do
  [ -n "$entry" ] || continue
  unzip -p "$AAB" "$entry" >> "$WORK/aab-dex.bin"
done <<< "$DEX_ENTRIES"
if grep -aq "constant-field-value-24680" "$WORK/aab-dex.bin"; then
  fail "AAB 的 dex 里仍有 ConstantValue 明文（ConstantValue 通道没生效）"
fi
ok "AAB 的 dex 里 ConstantValue 明文已消失"
# 精确匹配 app 探针自己的字符串：库通道的 lib-per-site-probe-value 是另一条通道的输出。
if strings "$WORK/aab-dex.bin" | grep -qx "per-site-probe-value"; then
  fail "AAB 的 dex 里仍有 per-site 明文（per-site 通道没生效）"
fi
ok "AAB 的 dex 里 per-site 明文已消失"

AAPT2=$(ls -d "$SDK_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)
[ -n "$AAPT2" ] && [ -x "$AAPT2" ] || skip "找不到 aapt2（需要 Android SDK build-tools）"

# 用 Gradle 解析 bundletool 的完整 classpath（缓存里的 jar 是 thin jar）。
# 版本要试多个：AGP 8.0.2 拉的是 1.13.2，8.13 拉的是 1.17.2，CI 上先命中的是哪个取决于缓存。
CP=""
for version in ${MOLT_BUNDLETOOL_VERSIONS:-1.17.2 1.13.2}; do
  cat > "$WORK/settings.gradle.kts" <<'EOF'
rootProject.name = "molt-bundletool"
EOF
  cat > "$WORK/build.gradle.kts" <<EOF
repositories { google(); mavenCentral() }
val bt: Configuration by configurations.creating
dependencies { bt("com.android.tools.build:bundletool:$version") }
tasks.register("printClasspath") {
    doLast { println(bt.files.joinToString(":") { it.absolutePath }) }
}
EOF
  if "$GRADLEW" -p "$WORK" printClasspath --console=plain --offline -q > "$WORK/cp.txt" 2>"$WORK/cp.err"; then
    CP=$(tail -1 "$WORK/cp.txt")
    [ -n "$CP" ] && { echo "  bundletool ${version}（离线缓存）"; break; }
  fi
  printf '  （bundletool %s 离线不可用）\n' "$version"
done
# 离线都没有时再走一次在线解析：CI 的 Gradle 缓存是冷的，
# 只认离线会让这条检查在 CI 上永远跳过（跳过不等于通过）
if [ -z "$CP" ]; then
  for version in ${MOLT_BUNDLETOOL_VERSIONS:-1.17.2 1.13.2}; do
    cat > "$WORK/build.gradle.kts" <<EOF
repositories { google(); mavenCentral() }
val bt: Configuration by configurations.creating
dependencies { bt("com.android.tools.build:bundletool:$version") }
tasks.register("printClasspath") {
    doLast { println(bt.files.joinToString(":") { it.absolutePath }) }
}
EOF
    if "$GRADLEW" -p "$WORK" printClasspath --console=plain -q > "$WORK/cp.txt" 2>"$WORK/cp.err"; then
      CP=$(tail -1 "$WORK/cp.txt")
      [ -n "$CP" ] && { echo "  bundletool ${version}（在线下载）"; break; }
    fi
    printf '  （bundletool %s 在线解析也失败：%s）\n' "$version" "$(tail -1 "$WORK/cp.err")"
  done
fi
[ -n "$CP" ] || skip "解析 bundletool 失败（离线与在线都不可用）"
ok "bundletool classpath：$(echo "$CP" | tr ':' '\n' | wc -l | tr -d ' ') 个 jar"

if ! java -cp "$CP" com.android.tools.build.bundletool.BundleToolMain version > "$WORK/version.txt" 2>&1; then
  skip "bundletool 无法运行：$(head -1 "$WORK/version.txt")"
fi
ok "bundletool $(head -1 "$WORK/version.txt")"

echo "  从 AAB 生成 universal APK …"
if ! java -cp "$CP" com.android.tools.build.bundletool.BundleToolMain build-apks \
    --bundle="$AAB" --output="$WORK/out.apks" --mode=universal --overwrite \
    --aapt2="$AAPT2" > "$WORK/build.log" 2>&1; then
  tail -5 "$WORK/build.log" | sed 's/^/    /'
  fail "bundletool 还原失败：混淆后的 AAB 不是自洽的（Play 端同样会失败）"
fi
ok "AAB 可被 bundletool 还原成 APK（$(stat -f%z "$WORK/out.apks" 2>/dev/null || stat -c%s "$WORK/out.apks") bytes）"

# 还原出的 APK 里资源名应当仍是混淆后的形态（说明改名在 bundle 层真的生效）
unzip -qo "$WORK/out.apks" universal.apk -d "$WORK" 2>/dev/null || unzip -qo "$WORK/out.apks" -d "$WORK" 2>/dev/null
APK_IN_APKS=$(ls "$WORK"/*.apk 2>/dev/null | head -1)
if [ -n "$APK_IN_APKS" ]; then
  "$AAPT2" dump resources "$APK_IN_APKS" > "$WORK/resources.txt" 2>/dev/null
  if grep -q "color_2E79B8" "$WORK/resources.txt"; then
    fail "还原出的 APK 里仍出现原始资源名 color_2E79B8（混淆没生效）"
  fi
  ok "还原出的 APK 里原始资源名已消失"

  # res/raw 加密（sample 开启 includeRawResources）：还原后的 APK 里至少一个 res 条目
  # 以 MOLTRAW 魔数开头。只扫 res/（样本量小），不碰 assets。
  raw_encrypted=0
  for entry in $(unzip -Z1 "$APK_IN_APKS" 2>/dev/null | grep '^res/'); do
    magic=$(unzip -p "$APK_IN_APKS" "$entry" 2>/dev/null | head -c 8 | od -An -tx1 | tr -d ' \n')
    [ "$magic" = "4d4f4c5452415700" ] && raw_encrypted=$((raw_encrypted + 1))
  done
  [ "$raw_encrypted" -ge 1 ] || fail "还原出的 APK 里没有 MOLTRAW 条目（res/raw 加密没生效？）"
  ok "还原出的 APK 里 res/raw 密文条目：${raw_encrypted} 个"
fi

# 可选 AAB 运行时：有设备时用 bundletool 还原出的 universal APK 安装并跑 1.6 探针；
# CI 的 extra-checks 没有模拟器会跳过（跳过不等于通过，但 AAB 运行时仍由
# runtime-smoke 的 APK 通道 + 这里的构建期断言兜底）。
ADB="${SDK_HOME}/platform-tools/adb"
if [ ! -x "$ADB" ]; then ADB=$(command -v adb 2>/dev/null || true); fi
ONLINE=""
if [ -n "$ADB" ] && [ -x "$ADB" ]; then
  ONLINE=$("$ADB" devices | awk -F'\t' '$2 == "device" {print $1}' | head -1)
fi
if [ -n "$ONLINE" ] && [ -n "$APK_IN_APKS" ]; then
  echo "  设备 $ONLINE 可用：AAB 还原 APK 运行时验收 …"
  if "$ROOT/scripts/runtime-acceptance.sh" --app --apk "$APK_IN_APKS" --keep > "$WORK/runtime.log" 2>&1; then
    ok "AAB 还原 APK 运行时探针通过（const/lookup/perseite/fogbench）"
  else
    tail -20 "$WORK/runtime.log" | sed 's/^/    /'
    fail "AAB 还原 APK 运行时探针失败"
  fi
else
  echo "  （无设备：跳过 AAB 运行时验收）"
fi

echo "  通过"
