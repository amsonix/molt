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

AAPT2=$(ls -d "$SDK_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)
[ -n "$AAPT2" ] && [ -x "$AAPT2" ] || skip "找不到 aapt2（需要 Android SDK build-tools）"

# 用 Gradle 解析 bundletool 的完整 classpath（缓存里的 jar 是 thin jar）
cat > "$WORK/settings.gradle.kts" <<'EOF'
rootProject.name = "molt-bundletool"
EOF
cat > "$WORK/build.gradle.kts" <<'EOF'
repositories { google(); mavenCentral() }
val bt: Configuration by configurations.creating
dependencies { bt("com.android.tools.build:bundletool:1.17.2") }
tasks.register("printClasspath") {
    doLast { println(bt.files.joinToString(":") { it.absolutePath }) }
}
EOF
if ! "$GRADLEW" -p "$WORK" printClasspath --console=plain --offline -q > "$WORK/cp.txt" 2>"$WORK/cp.err"; then
  skip "解析 bundletool 失败（离线缓存里没有）：$(tail -1 "$WORK/cp.err")"
fi
CP=$(tail -1 "$WORK/cp.txt")
[ -n "$CP" ] || skip "bundletool classpath 为空"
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
fi

echo "  通过"
