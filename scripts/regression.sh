#!/usr/bin/env bash
# 三通道回归：app / library 单模块(single) / library 整包(merge)
#
# 用法：
#   scripts/regression.sh              # 全跑（单元 + E2E + 三条通道 + 产物断言）
#   scripts/regression.sh --fast       # 跳过 AGP E2E 探针（省 20~30 秒）
#   scripts/regression.sh --consumer   # 额外跑"独立宿主工程消费 AAR"（最慢，也最接近真实）
#
# 3b/6 段是 1.4 专项（G22–G25/G27/G29–G32）：控制流 A/B、attr/style、res/raw、fd 告警、CFG、so 扫描、完整性。
#
# 退出码：0 全绿；非 0 表示某一步失败（日志里会标红）。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SAMPLE="$ROOT/sample"
GRADLEW="$ROOT/gradlew"

FAST=0
CONSUMER=0
AGP_MATRIX=0
AAB_CHECK=0
RUNTIME=0
for arg in "$@"; do
  case "$arg" in
    --fast) FAST=1 ;;
    --consumer) CONSUMER=1 ;;
    --agp-matrix) AGP_MATRIX=1 ;;
    --aab) AAB_CHECK=1 ;;
    --runtime) RUNTIME=1 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "unknown arg: $arg"; exit 2 ;;
  esac
done

PASS=0
FAIL=0
declare -a RESULTS=()

step() { printf '\n\033[1m▶ %s\033[0m\n' "$1"; }
ok()   { PASS=$((PASS + 1)); RESULTS+=("  ✅ $1"); printf '  \033[32m✅ %s\033[0m\n' "$1"; }
bad()  { FAIL=$((FAIL + 1)); RESULTS+=("  ❌ $1"); printf '  \033[31m❌ %s\033[0m\n' "$1"; }

# 断言：文件里不该出现某字符串
absent() { # <file> <needle> <label>
  if grep -qa "$2" "$1" 2>/dev/null; then bad "$3（产物里仍有 $2）"; else ok "$3"; fi
}
# 断言：文件里应该出现某字符串
present() {
  if grep -qa "$2" "$1" 2>/dev/null; then ok "$3"; else bad "$3（产物里找不到 $2）"; fi
}
file_exists() {
  if [ -f "$1" ]; then ok "$2"; else bad "$2（缺少 $1）"; fi
}

# ---------------------------------------------------------------- 0. 发布插件
# sample 通过 mavenLocal 解析当前插件版本；升版后若没先发布，CI 会解析到旧版本/失败。
step "0/6 发布插件到 mavenLocal"
if "$GRADLEW" -p "$ROOT" :plugin:publishToMavenLocal --console=plain \
    > /tmp/molt-regression-publish.log 2>&1; then
  ok "插件已发布到 mavenLocal（版本 $(grep -m1 '^moltVersion=' "$ROOT/gradle.properties" | cut -d= -f2)）"
else
  bad "插件发布失败 → /tmp/molt-regression-publish.log"
fi

# ---------------------------------------------------------------- 1. 单元测试
# 从 SDK build-tools 或 PATH 里找工具；找不到就返回空（调用方跳过，不误报）
android_tool() {
  local name="$1"
  local home="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
  local found
  found=$(ls -d "$home"/build-tools/*/ 2>/dev/null | sort -V | tail -1)
  if [ -n "$found" ] && [ -x "$found$name" ]; then printf '%s' "$found$name"; return 0; fi
  command -v "$name" 2>/dev/null
}

step "1/6 单元 + 集成测试"
if "$GRADLEW" -p "$ROOT" :plugin:test :plugin:jacocoTestCoverageVerification --console=plain > /tmp/molt-regression-unit.log 2>&1; then
  TOTAL=$(grep -ho 'tests="[0-9]*"' "$ROOT"/plugin/build/test-results/test/TEST-*.xml 2>/dev/null \
    | sed 's/[^0-9]//g' | awk '{s+=$1} END {print s+0}')
  ok "单元测试通过（${TOTAL:-?} 条；行覆盖率 ≥55%）"
else
  bad "单元测试失败 → /tmp/molt-regression-unit.log"
fi

# ---------------------------------------------------------------- 2. AGP E2E
step "2/6 AGP E2E 探针（APK/AAB 变换 + AAR 合并）"
if [ "$FAST" = "1" ]; then
  printf '  （--fast：跳过）\n'
else
  if RUN_SHELL_TRANSFORM_E2E=1 "$GRADLEW" -p "$ROOT" :plugin:test \
      --tests "*AgpCompatibilityTest*" --console=plain > /tmp/molt-regression-e2e.log 2>&1; then
    ok "AGP E2E 8 条全通过"
  else
    bad "AGP E2E 失败 → /tmp/molt-regression-e2e.log"
  fi
fi

# ---------------------------------------------------------------- 3. app 通道
step "3/6 app 通道：APK + AAB"
if "$GRADLEW" -p "$SAMPLE" :app:assembleGoogleRelease :app:bundleGoogleRelease \
    --console=plain -Dorg.gradle.jvmargs=-Xmx3g > /tmp/molt-regression-app.log 2>&1; then
  ok "APK + AAB 构建通过"
  APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
  if [ -f "$APK" ]; then
    file_exists "$APK" "APK 产物存在"
    unzip -p "$APK" resources.arsc > /tmp/molt-app.arsc 2>/dev/null
    unzip -p "$APK" classes.dex > /tmp/molt-app.dex 2>/dev/null
    # 用 aapt2 解析资源表（arsc 是二进制，strings/grep 会误判）
    AAPT2="$(android_tool aapt2 || true)"
    if [ -x "$AAPT2" ]; then
      "$AAPT2" dump resources "$APK" > /tmp/molt-app-res.txt 2>/dev/null
      absent  /tmp/molt-app-res.txt "color/color_2E79B8"      "资源名混淆生效（color_2E79B8 已消失）"
      present /tmp/molt-app-res.txt "drawable/library_drawable_2" "keep.xml 资源保持原名"
    else
      printf '  （找不到 aapt2，跳过资源表断言）\n'
    fi
    absent /tmp/molt-app.dex "LibraryActivity" "类名混淆生效（LibraryActivity 已消失）"
    if python3 "$ROOT/scripts/artifact_budget.py" --apk "$APK" --check \
        > /tmp/molt-artifact-budget.log 2>&1; then
      ok "体积预算内（APK/DEX 相对 scripts/artifact-budget.json）"
    else
      bad "体积预算超限 → /tmp/molt-artifact-budget.log"
    fi
    if python3 "$ROOT/scripts/concat_ref_check.py" --apk "$APK" \
        > /tmp/molt-concat-ref.log 2>&1; then
      ok "concat helper 无悬空引用"
    else
      case $? in
        3) printf '  （无 dexdump，跳过 concat 引用扫描）\n' ;;
        *) bad "concat helper 存在悬空引用 → /tmp/molt-concat-ref.log" ;;
      esac
    fi
  else
    bad "找不到 APK（${APK}）"
  fi
else
  bad "app 构建失败 → /tmp/molt-regression-app.log"
fi

# ---------------------------------------------------------------- 3b. 1.4 专项
step "3b/6 1.4 专项：控制流 A/B + attr/style + res/raw 密文"
APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
AAB="$SAMPLE/app/build/outputs/bundle/googleRelease/app-google-release.aab"
AAPT2_14=$(android_tool aapt2 || true)
DEXDUMP_14=$(android_tool dexdump || true)

sha256_of() {
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    sha256sum "$1" | awk '{print $1}'
  fi
}
dex_sha_of() {
  unzip -p "$1" classes.dex > /tmp/molt-1.4.dex 2>/dev/null || return 1
  sha256_of /tmp/molt-1.4.dex
}
# 统计 zip 内某前缀条目以 MOLTRAW 开头的数量
count_moltraw() { # <zip> <prefix>
  local zip="$1" prefix="$2" count=0 entry magic
  while read -r entry; do
    [ -n "$entry" ] || continue
    magic=$(unzip -p "$zip" "$entry" 2>/dev/null | head -c 8 | od -An -tx1 | tr -d ' \n')
    [ "$magic" = "4d4f4c5452415700" ] && count=$((count + 1))
  done < <(unzip -Z1 "$zip" 2>/dev/null | grep "^${prefix}")
  printf '%s' "$count"
}

if [ ! -f "$APK" ]; then
  bad "1.4 专项：缺少 APK（${APK}）"
else
  # G22：关两次必须同哈希；打开必须变；--info 必须有 L1/L2 计数
  "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
      --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain > /tmp/molt-1.4-cf-off1.log 2>&1
  off1=$(dex_sha_of "$APK" || true)
  "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
      --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain > /tmp/molt-1.4-cf-off2.log 2>&1
  off2=$(dex_sha_of "$APK" || true)
  cp /tmp/molt-1.4.dex /tmp/molt-1.4-off.dex 2>/dev/null || true
  if [ -n "$off1" ] && [ "$off1" = "$off2" ]; then
    ok "G22 控制流关闭：两次构建 classes.dex 哈希一致"
  else
    bad "G22 控制流关闭：两次构建 dex 不一致（$off1 vs ${off2}）"
  fi

  "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease \
      --rerun-tasks --no-build-cache --info -Dorg.gradle.jvmargs=-Xmx3g --console=plain > /tmp/molt-1.4-cf-on.log 2>&1
  on=$(dex_sha_of "$APK" || true)
  cp /tmp/molt-1.4.dex /tmp/molt-1.4-on.dex 2>/dev/null || true
  if [ -n "$on" ] && [ "$on" != "$off1" ]; then
    ok "G22 控制流打开：classes.dex 哈希改变"
  else
    bad "G22 控制流打开：dex 哈希没有变化（${on:-空}）"
  fi
  cf_line=$(grep -ao "控制流混淆 L1=[0-9]* 处 L2=[0-9]* 处" /tmp/molt-1.4-cf-on.log | tail -1)
  if [ -n "$cf_line" ]; then
    ok "G22 控制流计数：$cf_line"
  else
    bad "G22 控制流计数：--info 日志里找不到 L1/L2（见 /tmp/molt-1.4-cf-on.log）"
  fi

  # G29：CFG 基本块（反混淆成本指标）必须随控制流开启而增加
  if [ -n "$DEXDUMP_14" ] && [ -f /tmp/molt-1.4-off.dex ] && [ -f /tmp/molt-1.4-on.dex ]; then
    off_blocks=$("$DEXDUMP_14" -d /tmp/molt-1.4-off.dex 2>/dev/null \
      | python3 "$ROOT/scripts/dex_cfg.py" \
      | python3 -c 'import json,sys;print(json.load(sys.stdin)["totals"]["blocks"])' 2>/dev/null || true)
    on_blocks=$("$DEXDUMP_14" -d /tmp/molt-1.4-on.dex 2>/dev/null \
      | python3 "$ROOT/scripts/dex_cfg.py" \
      | python3 -c 'import json,sys;print(json.load(sys.stdin)["totals"]["blocks"])' 2>/dev/null || true)
    if [ -n "$off_blocks" ] && [ -n "$on_blocks" ] && [ "$on_blocks" -gt "$off_blocks" ]; then
      ok "G29 CFG 基本块：${off_blocks} → ${on_blocks}（+$((on_blocks - off_blocks))）"
    else
      bad "G29 CFG 基本块没有增加（off=${off_blocks:-?} on=${on_blocks:-?}）"
    fi
  else
    printf '  （缺少 dexdump 或 dex 临时文件，跳过 G29）\n'
  fi

  # G30/G31：so 明文扫描报告 + 构建期完整性报告
  if grep -aq "so 明文扫描" /tmp/molt-1.4-cf-on.log; then
    ok "G30 so 明文扫描已执行"
  else
    bad "G30 so 明文扫描日志缺失"
  fi
  if [ -f "$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/native-scan.txt" ]; then
    ok "G30 native-scan.txt 已生成"
  else
    bad "G30 native-scan.txt 缺失"
  fi
  INTEGRITY="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/integrity-report.txt"
  if [ -f "$INTEGRITY" ] && grep -q "certificateSha256=" "$INTEGRITY"; then
    ok "G31 完整性报告：$(grep -m1 certificateSha256= "$INTEGRITY")"
  else
    bad "G31 integrity-report.txt 缺失或没有证书摘要"
  fi

  # G27：AAB 走同一条 DEX 改写链，日志也必须有计数
  if [ -f "$AAB" ]; then
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformBundleGoogleRelease \
        --rerun-tasks --no-build-cache --info -Dorg.gradle.jvmargs=-Xmx3g --console=plain > /tmp/molt-1.4-cf-aab.log 2>&1; then
      if grep -aq "控制流混淆 L1=" /tmp/molt-1.4-cf-aab.log; then
        ok "G27 AAB 控制流计数出现"
      else
        bad "G27 AAB 控制流计数缺失（见 /tmp/molt-1.4-cf-aab.log）"
      fi
      if grep -aq "DEX 结构校验通过" /tmp/molt-1.4-cf-aab.log; then
        ok "G40 AAB DEX 结构校验日志出现"
      else
        bad "G40 AAB DEX 结构校验日志缺失"
      fi
    else
      bad "G27 AAB transform 失败 → /tmp/molt-1.4-cf-aab.log"
    fi
  else
    printf '  （找不到 AAB，跳过 G27）\n'
  fi

  # G32：ASM CFF（-Pcff）——方法数、单方法基本块、DEX 基线
  # 不要用 mapping.txt 选 CffMath：CFF 之后 R8 的 mapping 右边不一定是最终 DEX 类名
  # （post-R8 重命名会再搬一次），R8 也可能丢掉该类的 method mapping。
  # 改为与 -PcffKeep（CFF 关闭）逐类比较：被 CFF 处理过的类，top2 基本块会同时增加。
  CFF_G32_OK=0
  if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -Pcff \
      --rerun-tasks --no-build-cache --console=plain > /tmp/molt-cff-g32.log 2>&1; then
    # 具体数字取决于编译 sample 的 JDK/AGP（javac 输出不同，CFF 候选就不同），
    # 因此只要求“确实平坦化了方法”，强度由下面的基本块基线与确定性断言保证。
    CFF_COUNT=$(grep -ao "CFF 平坦化方法数=[0-9]*" /tmp/molt-cff-g32.log | head -1 | cut -d= -f2)
    if [ -n "${CFF_COUNT:-}" ] && [ "$CFF_COUNT" -gt 0 ]; then
      ok "G32 CFF 平坦化方法数=$CFF_COUNT"
    else
      bad "G32 CFF 平坦化方法数缺失或为 0"
    fi
    CFF_APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
    DEXDUMP="$(android_tool dexdump || true)"
    if [ -f "$CFF_APK" ] && [ -n "$DEXDUMP" ]; then
      unzip -p "$CFF_APK" classes.dex > /tmp/molt-cff-g32.dex
      "$DEXDUMP" -d /tmp/molt-cff-g32.dex 2>/dev/null | python3 "$ROOT/scripts/dex_cfg.py" > /tmp/molt-cff-g32.json
      CFF_G32_OK=1
    else
      bad "G32 缺少 APK/dexdump"
    fi
  else
    bad "G32 -Pcff 构建失败 → /tmp/molt-cff-g32.log"
  fi

  # G32b：keep-only 基线对比——CFF 必须让某个类的 top2 方法基本块都增加
  if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PcffKeep \
      --rerun-tasks --no-build-cache --console=plain > /tmp/molt-cff-keep-g32.log 2>&1; then
    KEEP_APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
    if [ "$CFF_G32_OK" = 1 ] && [ -f "$KEEP_APK" ]; then
      unzip -p "$KEEP_APK" classes.dex > /tmp/molt-cff-keep-g32.dex
      "$DEXDUMP" -d /tmp/molt-cff-keep-g32.dex 2>/dev/null | python3 "$ROOT/scripts/dex_cfg.py" > /tmp/molt-cff-keep-g32.json
      if python3 - /tmp/molt-cff-keep-g32.json /tmp/molt-cff-g32.json <<'PY'
import collections, json, sys

def top2(path):
    by_class = collections.defaultdict(list)
    for method in json.load(open(path))["methods"]:
        by_class[method["method"].split("->", 1)[0]].append(method["blocks"])
    return {owner: sorted(blocks, reverse=True) for owner, blocks in by_class.items()}

base, cff = top2(sys.argv[1]), top2(sys.argv[2])
moved = [
    owner for owner in base.keys() & cff.keys()
    if len(base[owner]) >= 2 and len(cff[owner]) >= 2
    and cff[owner][0] > base[owner][0] and cff[owner][1] > base[owner][1]
]
if not moved:
    print("  \033[31m❌\033[0m G32b CFF 未找到 top2 基本块同时增加的类")
    sys.exit(1)

best = max(moved, key=lambda owner: (cff[owner][0] - base[owner][0], cff[owner][1] - base[owner][1], owner))
cff_blocks = cff[best]
if cff_blocks[0] >= 15 and sum(1 for block in cff_blocks if block >= 10) >= 2:
    print(f"  \033[32m✅\033[0m G32 CFF 单方法基本块：{cff_blocks[:3]}（{best}）")
    print(f"  \033[32m✅\033[0m G32b CFF 基线：{base[best][:2]} → {cff_blocks[:2]}；"
          f"top2 同时增加的类={len(moved)}，代表={best}")
else:
    print(f"  \033[31m❌\033[0m G32 CFF 单方法基本块不足：{cff_blocks[:3]}（{best}）")
    print(f"  \033[31m❌\033[0m G32b CFF 基线未增加：{base[best][:2]} → {cff_blocks[:2]}")
    sys.exit(1)
PY
      then
        ok "G32 CFF 单方法基本块"
        ok "G32b CFF 相对 keep-only 基线增加"
      else
        bad "G32 CFF 单方法基本块不足"
        bad "G32b CFF 块数没有超过 keep-only 基线"
      fi
    else
      bad "G32b 缺少 CFF baseline APK/CFG"
    fi
  else
    bad "G32b -PcffKeep 构建失败 → /tmp/molt-cff-keep-g32.log"
  fi

  # G32c：同一输入连续构建，classes.dex 必须字节一致
  if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -Pcff \
      --rerun-tasks --no-build-cache --console=plain > /tmp/molt-cff-det-g32.log 2>&1; then
    CFF_DET_APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
    if [ -f "$CFF_DET_APK" ] && [ -f /tmp/molt-cff-g32.dex ]; then
      unzip -p "$CFF_DET_APK" classes.dex > /tmp/molt-cff-det-g32.dex
      H1=$(shasum -a 256 /tmp/molt-cff-g32.dex | awk '{print $1}')
      H2=$(shasum -a 256 /tmp/molt-cff-det-g32.dex | awk '{print $1}')
      if [ "$H1" = "$H2" ]; then
        ok "G32c CFF DEX 确定性：${H1:0:16}…"
      else
        bad "G32c CFF DEX 不确定：$H1 vs $H2"
      fi
    else
      bad "G32c 缺少用于比较的 DEX"
    fi
  else
    bad "G32c CFF 重建失败 → /tmp/molt-cff-det-g32.log"
  fi

  # G23：attr 默认保留、style 已改短；AAB 映射无 R.attr、styleable 已改名
  if [ -n "$AAPT2_14" ] && [ -x "$AAPT2_14" ]; then
    "$AAPT2_14" dump resources "$APK" > /tmp/molt-1.4-res.txt 2>/dev/null
    present /tmp/molt-1.4-res.txt "attr/fullscreenBackgroundColor" "G23 APK attr 名默认保留"
    absent  /tmp/molt-1.4-res.txt "style/MoltProbeTheme"           "G23 APK style 名已改短"
  else
    printf '  （找不到 aapt2，跳过 G23 的 APK 断言）\n'
  fi
  MAP14="$SAMPLE/build/molt/googleRelease/bundle-resource/resources-mapping.txt"
  if [ -f "$MAP14" ]; then
    if grep -q "R\.attr\." "$MAP14"; then
      bad "G23 AAB 映射里出现 R.attr（attr 应默认保留）"
    else
      ok "G23 AAB 映射 R.attr 0 条"
    fi
    if grep -q "R\.styleable\.MoltProbeView -> .*MoltProbeView" "$MAP14"; then
      bad "G23 AAB styleable 未改名"
    else
      ok "G23 AAB styleable 已改名"
    fi
  else
    printf '  （找不到 AAB mapping，跳过 G23 的 AAB 断言）\n'
  fi

  # G24：APK/AAB 至少一个命中条目以 MOLTRAW 开头
  apk_raw=$(count_moltraw "$APK" "res/")
  if [ "${apk_raw:-0}" -ge 1 ]; then
    ok "G24 APK res/raw 密文条目：$apk_raw 个"
  else
    bad "G24 APK 里没有 MOLTRAW 条目"
  fi
  if [ -f "$AAB" ]; then
    aab_raw=$(count_moltraw "$AAB" "base/res/")
    if [ "${aab_raw:-0}" -ge 1 ]; then
      ok "G24 AAB res/raw 密文条目：$aab_raw 个"
    else
      bad "G24 AAB 里没有 MOLTRAW 条目"
    fi
  fi

  # G25：-PfdProbe 生成带 openRawResourceFd 的探针类，构建期必须告警
  if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PfdProbe \
      --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain \
      > /tmp/molt-1.4-fd.log 2>&1; then
    if grep -aq "openRawResourceFd" /tmp/molt-1.4-fd.log && grep -aq "molt_raw_probe.txt" /tmp/molt-1.4-fd.log; then
      ok "G25 fd 冲突告警出现（openRawResourceFd + 文件名）"
    else
      bad "G25 fd 冲突告警缺失（见 /tmp/molt-1.4-fd.log）"
    fi
  else
    bad "G25 -PfdProbe 构建失败 → /tmp/molt-1.4-fd.log"
  fi
  # 去掉探针类，恢复默认产物，供后面的可复现/签名步骤使用
  if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease \
      --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain \
      > /tmp/molt-1.4-restore.log 2>&1; then
    ok "G25 后恢复默认 APK 构建"
  else
    bad "G25 后恢复默认构建失败 → /tmp/molt-1.4-restore.log"
  fi
fi

# ---------------------------------------------------------------- 3c. JVM/JAR 通道
step "3c/6 JVM 通道：纯 java-library jar 混淆（CFF + 字符串加密 + 真 JVM 运行）"
if "$GRADLEW" -p "$SAMPLE" :jvm:jar --rerun-tasks --console=plain \
    > /tmp/molt-regression-jvm.log 2>&1; then
  JVM_JAR="$SAMPLE/jvm/build/libs/jvm-1.0.0.jar"
  if [ -f "$JVM_JAR" ]; then
    ok "JAR 通道构建通过（:jvm:jar）"
    if grep -qa "moltObfuscateJar" /tmp/molt-regression-jvm.log && grep -qa "molt: jar 混淆完成" /tmp/molt-regression-jvm.log; then
      ok "moltObfuscateJar 任务触发（统一 id 分流到 JAR 通道）"
      JVM_GATE_REPORT="$SAMPLE/jvm/build/libs/string-gate-report-jar.txt"
      if [ -f "$JVM_GATE_REPORT" ] && grep -q '^status=PASS$' "$JVM_GATE_REPORT" && grep -q '^gate=fail$' "$JVM_GATE_REPORT"; then
        ok "1.6 JAR class-file 自检：status=PASS、legacy fail 档"
      else
        bad "1.6 JAR class-file 自检缺失或非 PASS → $JVM_GATE_REPORT"
      fi
    else
      bad "moltObfuscateJar 未触发"
    fi
    if grep -qa "平坦化方法=[1-9]" /tmp/molt-regression-jvm.log; then
      ok "CFF 平坦化生效（方法数 > 0）"
    else
      bad "CFF 未平坦化任何方法"
    fi
    if grep -qa "加密字符串=[1-9]" /tmp/molt-regression-jvm.log; then
      ok "字符串加密生效（加密数 > 0）"
    else
      bad "字符串未加密"
    fi
    if unzip -l "$JVM_JAR" 2>/dev/null | grep -qa "molt/jvm/StringFog.class"; then
      ok "StringFog helper 打入 jar"
    else
      bad "StringFog helper 缺失"
    fi
    if grep -qa "改名类=[1-9]" /tmp/molt-regression-jvm.log; then
      ok "类名改名生效（改名数 > 0）"
    else
      bad "类名未生效"
    fi
    JVM_LIST=$(unzip -l "$JVM_JAR" 2>/dev/null)
    if printf '%s' "$JVM_LIST" | grep -qa "Xf3.class" && ! printf '%s' "$JVM_LIST" | grep -qa "SecretFixture.class"; then
      ok "改名后新类名存在、旧类名消失"
    else
      bad "类名改名产物异常"
    fi
    if absent "$JVM_JAR" "hello-molt-jar-channel-secret" "明文不残留在 jar 字节码里"; then :; fi
    # 真 JVM：直接运行混淆后的 jar，输出必须是原文明文（验证 helper d() 解密正确）
    JVM_OUT=$(java -cp "$JVM_JAR" com.example.molt.jvm.Main 2>/dev/null)
    JVM_L1=$(printf '%s\n' "$JVM_OUT" | sed -n 1p)
    JVM_L2=$(printf '%s\n' "$JVM_OUT" | sed -n 2p)
    if [ "$JVM_L1" = "hello-molt-jar-channel-secret:positive" ]; then
      ok "真 JVM 运行混淆 jar 解出明文（LDC 通道）"
    else
      bad "真 JVM 运行输出异常: $JVM_OUT"
    fi
    # ConstantValue 通道：字段初值被换密文、<clinit> 里还原。两条通道分开断言，
    # 否则一条挂了会被另一条的"通过"盖住——D4 上一版就是这么绿着过的。
    if [ "$JVM_L2" = "constant-secret-jar-13579" ]; then
      ok "真 JVM 读回 static final String 明文（ConstantValue 通道）"
    else
      bad "ConstantValue 通道运行时输出异常: '$JVM_L2'"
    fi
    # 零 Android 依赖：发布 POM 不得含 bundletool / AGP（纯 JVM 项目无需 google() 仓库）
    POM="$HOME/.m2/repository/io/github/amsonix/molt/plugin/$(grep -m1 '^moltVersion=' "$ROOT/gradle.properties" | cut -d= -f2)/plugin-$(grep -m1 '^moltVersion=' "$ROOT/gradle.properties" | cut -d= -f2).pom"
    if [ -f "$POM" ] && ! grep -qaE "bundletool|android.gradle.plugin|com.android.tools" "$POM"; then
      ok "插件 POM 零 Android 依赖（无 bundletool/AGP）"
    else
      bad "插件 POM 含 Android 依赖或 POM 缺失: $POM"
    fi
    jvm_methods() { grep -aoE "平坦化方法=[0-9]+" "$1" | head -1 | cut -d= -f2; }
    BASE_M=$(jvm_methods /tmp/molt-regression-jvm.log)

    run_jvm_probe() {
      "$GRADLEW" -p "$SAMPLE" :jvm:jar --rerun-tasks --console=plain "${@:2}" > "$1" 2>&1
    }
    run_jvm_probe /tmp/molt-jvm-skip.log -PjvmSkipLoops=true
    SKIP_M=$(jvm_methods /tmp/molt-jvm-skip.log)
    if [ -n "$SKIP_M" ] && [ "$SKIP_M" -lt "$BASE_M" ]; then
      ok "CFF skipLoops skips loop method ($BASE_M -> $SKIP_M)"
    else
      bad "skipLoops not effective (base=$BASE_M skip=$SKIP_M)"
    fi
    run_jvm_probe /tmp/molt-jvm-maxi.log -PjvmMaxInstructions=1
    MAXI_M=$(jvm_methods /tmp/molt-jvm-maxi.log)
    if [ "$MAXI_M" = "0" ]; then
      ok "CFF maxInstructions=1 skips oversized methods"
    else
      bad "maxInstructions not effective (methods=$MAXI_M)"
    fi
    run_jvm_probe /tmp/molt-jvm-maxb.log -PjvmMaxBlocks=1
    MAXB_M=$(jvm_methods /tmp/molt-jvm-maxb.log)
    if [ "$MAXB_M" = "0" ]; then
      ok "CFF maxBlocks=1 skips methods with too many blocks"
    else
      bad "maxBlocks not effective (methods=$MAXB_M)"
    fi
    run_jvm_probe /tmp/molt-jvm-excl.log "-PjvmExcludeMethods=com/example/molt/jvm/SecretFixture#greeting"
    EXCL_M=$(jvm_methods /tmp/molt-jvm-excl.log)
    if [ -n "$EXCL_M" ] && [ "$EXCL_M" -lt "$BASE_M" ]; then
      ok "CFF excludeMethods skips selected method ($BASE_M -> $EXCL_M)"
    else
      bad "excludeMethods not effective (base=$BASE_M excl=$EXCL_M)"
    fi
    run_jvm_probe /tmp/molt-jvm-dis.log -PjvmEnabled=false
    if grep -qaE "moltObfuscateJar SKIPPED" /tmp/molt-jvm-dis.log; then
      ok "enabled=false skips moltObfuscateJar"
    else
      bad "enabled=false did not skip task"
    fi
    run_jvm_probe /tmp/molt-jvm-restore.log
    RESTORE_M=$(jvm_methods /tmp/molt-jvm-restore.log)
    if [ "$RESTORE_M" = "$BASE_M" ]; then
      ok "JAR channel restored to default ($BASE_M)"
    else
      bad "JAR channel restore failed (base=$BASE_M restored=$RESTORE_M)"
    fi
    # projectPackagePrefixes: out-of-package class stays plaintext, in-package encrypted
    OUT_PLAIN=$(unzip -p "$JVM_JAR" com/outside/OutsideFixture.class 2>/dev/null | strings | grep -c "outside-fixture-plaintext-should-stay" || true)
    IN_PLAIN=$(unzip -p "$JVM_JAR" com/example/molt/jvm/Xf3.class 2>/dev/null | strings | grep -c "hello-molt-jar-channel-secret" || true)
    if [ "$OUT_PLAIN" -ge 1 ] && [ "$IN_PLAIN" -eq 0 ]; then
      ok "string encryption scoped to projectPackagePrefixes (outside stays plaintext)"
    else
      bad "string encryption scope wrong (outside=$OUT_PLAIN inside=$IN_PLAIN)"
    fi
    # 1.6 key model: same key -> same ciphertext; seed no longer changes it; different key differs.
    run_jvm_probe /tmp/molt-jvm-seed7a.log -PjvmSeed=7
    H7A=$(unzip -p "$JVM_JAR" com/example/molt/jvm/Xf3.class 2>/dev/null | shasum | awk '{print $1}')
    run_jvm_probe /tmp/molt-jvm-seed7b.log -PjvmSeed=7
    H7B=$(unzip -p "$JVM_JAR" com/example/molt/jvm/Xf3.class 2>/dev/null | shasum | awk '{print $1}')
    run_jvm_probe /tmp/molt-jvm-seed99.log -PjvmSeed=99
    H99=$(unzip -p "$JVM_JAR" com/example/molt/jvm/Xf3.class 2>/dev/null | shasum | awk '{print $1}')
    run_jvm_probe /tmp/molt-jvm-key-alt.log -PjvmKey=11111111111111111111111111111111
    HKEY=$(unzip -p "$JVM_JAR" com/example/molt/jvm/Xf3.class 2>/dev/null | shasum | awk '{print $1}')
    if [ "$H7A" = "$H7B" ] && [ "$H7A" = "$H99" ] && [ "$H7A" != "$HKEY" ]; then
      ok "key determinism (same key identical; seed differs but stays identical; different key differs)"
    else
      bad "key determinism failed (7a=$H7A 7b=$H7B 99=$H99 key=$HKEY)"
    fi
    run_jvm_probe /tmp/molt-jvm-seed-restore.log
  else
    bad "JAR 通道产物缺失: $JVM_JAR"
  fi
else
  bad "JAR 通道构建失败 → /tmp/molt-regression-jvm.log"
fi

# ---------------------------------------------------------------- 4. 整包 AAR
step "4/6 library 整包（mode=merge）：fat AAR"
if "$GRADLEW" -p "$SAMPLE" :library:moltAarPackageRelease \
    --console=plain -Dorg.gradle.jvmargs=-Xmx3g > /tmp/molt-regression-fat.log 2>&1; then
  AAR="$SAMPLE/library/build/molt-aar/release/library-1.0.0.aar"
  if [ -f "$AAR" ]; then
    ok "整包 AAR 构建通过"
    unzip -p "$AAR" R.txt > /tmp/molt-fat-rtxt.txt 2>/dev/null
    unzip -p "$AAR" proguard.txt > /tmp/molt-fat-proguard.txt 2>/dev/null
    AAR_GATE_REPORT="$SAMPLE/library/build/molt-aar/release/string-gate-report-aar.txt"
    if [ -f "$AAR_GATE_REPORT" ] && grep -q '^gate=fail$' "$AAR_GATE_REPORT" && ! grep -q '^status=FAIL$' "$AAR_GATE_REPORT"; then
      ok "1.6 AAR class-file 自检：legacy fail 档、非 FAIL"
    else
      bad "1.6 AAR class-file 自检缺失或 FAIL → $AAR_GATE_REPORT"
    fi
    absent  /tmp/molt-fat-rtxt.txt "color_2E79B8" "整包资源名混淆生效"
    present /tmp/molt-fat-rtxt.txt "lib_name"     "整包 keep 资源保留"
    file_exists "$SAMPLE/library/build/molt-aar/release/r8-mapping.txt"      "类名 mapping 产出"
    # 1.6 AAR 通道：classes.jar 里不能有明文；JVM 反射读回三处明文（per-site / ConstantValue / LDC）。
    unzip -p "$AAR" classes.jar > /tmp/molt-fat-classes.jar 2>/dev/null
    if unzip -p /tmp/molt-fat-classes.jar | grep -aq "lib-per-site-probe-value"; then
      bad "AAR classes.jar 里仍有 per-site 明文"
    else
      ok "1.6 AAR per-site 明文已消失"
    fi
    if unzip -p /tmp/molt-fat-classes.jar | grep -aq "lib-constant-probe-24680"; then
      bad "AAR classes.jar 里仍有 ConstantValue 明文"
    else
      ok "1.6 AAR ConstantValue 明文已消失"
    fi
    cat > /tmp/MoltAarProbe.java <<'JAVA'
    public class MoltAarProbe {
        public static void main(String[] args) throws Exception {
            Class<?> c = Class.forName("com.example.shell.lib.LibraryEncryptProbe");
            Object constant = c.getField("CONSTANT").get(null);
            Object first = c.getMethod("first").invoke(null);
            Object second = c.getMethod("second").invoke(null);
            Object plain = c.getMethod("plain").invoke(null);
            System.out.println("AARPROBE=" + constant + "|" + first + "|" + second + "|" + plain);
        }
    }
JAVA
    if java -cp /tmp/molt-fat-classes.jar /tmp/MoltAarProbe.java > /tmp/molt-aar-probe.log 2>&1; then
      if grep -q "AARPROBE=lib-constant-probe-24680|lib-per-site-probe-value|lib-per-site-probe-value|lib-plain-probe-value" /tmp/molt-aar-probe.log; then
        ok "1.6 AAR 反射读回：per-site + ConstantValue + LDC 明文"
      else
        bad "1.6 AAR 解密结果不符 → /tmp/molt-aar-probe.log"
      fi
    else
      bad "1.6 AAR 反射验证失败 → /tmp/molt-aar-probe.log"
    fi
    # G41 AAR retrace：AAR package 的 R8 mapping 还原被改名的方法（a -> readStyleable）。
    if "$GRADLEW" -p "$SAMPLE" :library:retraceReleaseAarStackTrace \
        -Pmolt.aarStacktrace="$ROOT/sample/library-retrace-probe.txt" --console=plain \
        > /tmp/molt-aar-retrace.log 2>&1; then
      AAR_RETRACED="$SAMPLE/library/build/molt/retrace-aar/release/retraced.txt"
      if [ -f "$AAR_RETRACED" ] && grep -q "LibraryView.readStyleable" "$AAR_RETRACED"; then
        ok "G41 AAR retrace 还原改名方法（a -> readStyleable）"
      else
        bad "G41 AAR retrace 输出不符 → $AAR_RETRACED"
      fi
    else
      bad "G41 AAR retrace 任务失败 → /tmp/molt-aar-retrace.log"
    fi
    file_exists "$SAMPLE/library/build/molt-aar/release/resource-mapping.txt" "资源 mapping 产出"
    # 可复现性：同一输入连跑两次，APK 必须字节相同
    # （假文件注入若用"当前时间"当条目时间戳，这里立刻会红）
    APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
    if [ -f "$APK" ]; then
      first=$(shasum -a 256 "$APK" | awk '{print $1}')
      if "$GRADLEW" -p "$SAMPLE" :app:assembleGoogleRelease --console=plain \
          -Dorg.gradle.jvmargs=-Xmx3g --rerun-tasks > /tmp/molt-regression-repro.log 2>&1; then
        second=$(shasum -a 256 "$APK" | awk '{print $1}')
        if [ "$first" = "$second" ]; then
          ok "可复现：两次构建的 APK 字节一致"
        else
          bad "APK 不可复现（$first != ${second}）"
        fi
      else
        bad "可复现性验证的第二次构建失败 → /tmp/molt-regression-repro.log"
      fi
    fi
    # 1.6 sample 开关：key 未设置告警；leakGate warn/off 档位（默认是 fail）
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PnoSampleKey \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-1.6-key-unset.log 2>&1; then
      if grep -q "stringEncrypt.key 未设置" /tmp/molt-1.6-key-unset.log; then
        ok "1.6 key 未设置：随机 128-bit + 告警"
      else
        bad "1.6 key 未设置：没有出现告警"
      fi
    else
      bad "1.6 key 未设置构建失败 → /tmp/molt-1.6-key-unset.log"
    fi
    GATE_REPORT="$SAMPLE/app/build/intermediates/molt-strenc/googleRelease/string-gate-report.txt"
    # 真实明文残留（-PleakProbe）：LeakProbe 在加密选择集内，注解值与已加密 per-site 串同值，
    # 加密后的类里仍有该明文。P0-1 起选择集源残留必须让 fail 门禁失败；下游/包外副本只作审计诊断。
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PleakProbe \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-real-leak-fail.log 2>&1; then
      bad "工程范围内的真实明文泄漏在 gate=fail 下本应失败，但构建成功"
    else
      if grep -q '^gate=fail$' "$GATE_REPORT" && grep -q '^status=FAIL$' "$GATE_REPORT" \
          && grep -qE '^inScopeLeaked=[1-9][0-9]*$' "$GATE_REPORT" \
          && grep -qE '^projectPackageLeaked=[1-9][0-9]*$' "$GATE_REPORT" \
          && grep -q '^externalLeaked=0$' "$GATE_REPORT" \
          && grep -q '^sourceResidualChecked=true$' "$GATE_REPORT" \
          && grep -q '^constantValueStillInStaticValues=0$' "$GATE_REPORT"; then
        ok "工程范围内真实明文泄漏：gate=fail 失败并写出 inScopeLeaked>0"
      else
        bad "真实明文泄漏报告不符（见 ${GATE_REPORT}）→ /tmp/molt-real-leak-fail.log"
      fi
    fi
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PleakProbe \
        -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=warn \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-real-leak-warn.log 2>&1; then
      if grep -q '^gate=warn$' "$GATE_REPORT" && grep -q '^status=PASS_WITH_WARNINGS$' "$GATE_REPORT" \
          && grep -qE '^inScopeLeaked=[1-9][0-9]*$' "$GATE_REPORT"; then
        ok "工程范围内真实明文泄漏：gate=warn 仅告警（status=PASS_WITH_WARNINGS）"
      else
        bad "真实明文泄漏 warn 报告不符（见 ${GATE_REPORT}）→ /tmp/molt-real-leak-warn.log"
      fi
    else
      bad "真实明文泄漏 warn 档不应让构建失败 → /tmp/molt-real-leak-warn.log"
    fi
    # 通道级失效（空清单）：fail 必须让构建失败；warn 只写 PASS_WITH_WARNINGS。
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-1.6-gate-empty-fail.log 2>&1; then
      bad "1.6 空清单 + gate=fail 本应失败，但构建成功"
    else
      if grep -q "自检清单为空" /tmp/molt-1.6-gate-empty-fail.log \
          && grep -q '^status=FAIL$' "$GATE_REPORT"; then
        ok "1.6 空清单 + gate=fail 构建失败并写 status=FAIL"
      else
        bad "1.6 空清单 + gate=fail 失败原因不符 → /tmp/molt-1.6-gate-empty-fail.log"
      fi
    fi
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PleakGateEmpty \
        -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=warn \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-1.6-gate-empty-warn.log 2>&1; then
      if grep -q '^gate=warn$' "$GATE_REPORT" && grep -q '^status=PASS_WITH_WARNINGS$' "$GATE_REPORT"; then
        ok "1.6 空清单 + leakGate=warn 只告警（gate=warn, PASS_WITH_WARNINGS）"
      else
        bad "1.6 空清单 + leakGate=warn 报告不符（见 ${GATE_REPORT}）"
      fi
    else
      bad "1.6 空清单 + leakGate=warn 构建失败 → /tmp/molt-1.6-gate-empty-warn.log"
    fi
    if "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PleakProbe \
        -Pmolt.failOnConstantValueLeak=false -PmoltLeakGate=off \
        --rerun-tasks --no-build-cache --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-1.6-gate-off.log 2>&1; then
      if grep -q "gate=off" /tmp/molt-1.6-gate-off.log; then
        ok "1.6 真实泄漏 + leakGate=off 跳过自检"
      else
        bad "1.6 leakGate=off 没有跳过日志"
      fi
    else
      bad "1.6 leakGate=off 构建失败 → /tmp/molt-1.6-gate-off.log"
    fi
    # G41 retrace：sample 栈还原任务（内联帧 ShapeFixture 必须还原出来）
    if "$GRADLEW" -p "$SAMPLE" :app:retraceGoogleReleaseDexStackTrace \
        -Pmolt.stacktrace="$ROOT/sample/retrace-probe.txt" --console=plain \
        > /tmp/molt-1.6-retrace.log 2>&1; then
      RETRACED="$SAMPLE/app/build/molt/retrace/googleRelease/retraced.txt"
      if [ -f "$RETRACED" ] && grep -q "ShapeFixture" "$RETRACED" && grep -q "MainActivity.onCreate" "$RETRACED"; then
        ok "G41 retrace 还原内联帧与源码行"
      else
        bad "G41 retrace 输出缺内联帧 → $RETRACED"
      fi
    else
      bad "G41 retrace 任务失败 → /tmp/molt-1.6-retrace.log"
    fi

    # A11：转换后的 APK 必须仍能通过签名校验与 4 字节对齐（很多设备/商店会拒未对齐包）
    APKSIGNER=$(android_tool apksigner)
    ZIPALIGN=$(android_tool zipalign)
    if [ -n "$APKSIGNER" ]; then
      if "$APKSIGNER" verify "$APK" > /tmp/molt-regression-apksigner.log 2>&1; then
        ok "APK 签名校验通过（apksigner）"
      else
        bad "APK 签名校验失败 → /tmp/molt-regression-apksigner.log"
      fi
    else
      printf '  （apksigner 不可用，跳过签名校验）\n'
    fi
    if [ -n "$ZIPALIGN" ]; then
      if "$ZIPALIGN" -c -v 4 "$APK" > /tmp/molt-regression-zipalign.log 2>&1; then
        ok "APK 4 字节对齐（zipalign -c）"
      else
        bad "APK 未对齐 → /tmp/molt-regression-zipalign.log"
      fi
    else
      printf '  （zipalign 不可用，跳过对齐校验）\n'
    fi
    # A12：AAB 能否被 bundletool 还原成 APK（阈值高、耗时长，按需开启）
    if [ "$AAB_CHECK" = "1" ]; then
      "$ROOT/scripts/verify-aab.sh" > /tmp/molt-regression-aab.log 2>&1
      case $? in
        0) ok "AAB 往返：bundletool 可还原成 APK" ;;
        3) printf '  （AAB 往返跳过：%s）\n' "$(grep -m1 -- '-' /tmp/molt-regression-aab.log | sed 's/.*m \?//')" ;;
        *) bad "AAB 往返验证失败 → /tmp/molt-regression-aab.log" ;;
      esac
    fi
    file_exists "$SAMPLE/library/build/molt-aar/release/merge-report.txt"     "合并报告产出"
    # AGP 兼容矩阵：aarPackage 曾因配置期解析只能跑在 8.13 上，逐档回归防复发。
    # 代价高（4 档 × 2~3 分钟），只在 --agp-matrix 时开。
    if [ "$AGP_MATRIX" = "1" ]; then
      for pair in "8.0.2:8.0" "8.5.1:8.7" "8.13.2:8.13" "9.3.1:9.5.0"; do
        agp="${pair%%:*}"; gr="${pair##*:}"
        # 每档跑三条，覆盖 library 通道的三个面：
        #   1) 整包合并（aarPackage mode=merge）
        #   2) library 与 app 都能应用插件（装配路径）
        #   3) arsc 混淆开启时 app 侧跳过编译期改名的边界
        #   4) single 模式必须拦下跨模块引用（该失败时失败，并点名资源）
        # 只跑一条时，跨版本只能证明"能合并"，证明不了另外两条路径。
        if RUN_SHELL_TRANSFORM_E2E=1 "$GRADLEW" :plugin:test \
            --tests "*AgpCompatibilityTest.smoke_libraryAarPackageMergesEmbeddedModule*" \
            --tests "*AgpCompatibilityTest.smoke_libraryAndAppBothApplyMoltPlugin*" \
            --tests "*AgpCompatibilityTest.smoke_appSkipsCompileTimeRenameWhenArscObfuscationEnabled*" \
            --tests "*AgpCompatibilityTest.smoke_librarySingleModeFailsOnCrossModuleReference*" \
            --tests "*AgpCompatibilityTest.smoke_cffAppliesAgainstConfiguredAgp*" \
            --tests "*AgpCompatibilityTest.smoke_1_6StringEncryptionAgainstConfiguredAgp*" \
            -PtestAgp="$agp" -PtestGradle="$gr" --rerun-tasks --console=plain \
            > "/tmp/molt-regression-agp-$agp.log" 2>&1; then
          ok "AAR/CFF/1.6 @ AGP $agp / Gradle ${gr}（合并 + 装配 + arsc 边界 + single 拦截 + CFF + 字符串门禁）"
        else
          bad "AAR 通道 @ AGP $agp 失败 → /tmp/molt-regression-agp-$agp.log"
        fi
      done
    fi
    # 增量正确性：输入没变时第二次必须是 UP-TO-DATE（输入声明漏了会退化成每次重跑）
    if "$GRADLEW" -p "$SAMPLE" :library:moltAarPackageRelease \
        --console=plain -Dorg.gradle.jvmargs=-Xmx3g \
        > /tmp/molt-regression-uptodate.log 2>&1; then
      if grep -q "Task :library:moltAarPackageRelease UP-TO-DATE" /tmp/molt-regression-uptodate.log; then
        ok "增量正确：输入未变时 UP-TO-DATE"
      else
        bad "第二次构建不是 UP-TO-DATE（任务输入可能声明不全）"
      fi
    else
      bad "增量验证的第二次构建失败 → /tmp/molt-regression-uptodate.log"
    fi
    [ -s /tmp/molt-fat-proguard.txt ] && ok "consumer rules 已写入 proguard.txt" \
      || bad "proguard.txt 为空"
  else
    bad "找不到整包 AAR"
  fi
else
  bad "整包构建失败 → /tmp/molt-regression-fat.log"
fi

# ---------------------------------------------------------------- 5. 单模块 AAR
step "5/6 library 单模块（mode=single）：无依赖模块"
if "$GRADLEW" -p "$SAMPLE" :solo:moltAarPackageRelease \
    --console=plain -Dorg.gradle.jvmargs=-Xmx3g > /tmp/molt-regression-single.log 2>&1; then
  SOLO="$SAMPLE/solo/build/molt-aar/release/solo-1.0.0.aar"
  if [ -f "$SOLO" ]; then
    ok "单模块 AAR 构建通过"
    unzip -p "$SOLO" R.txt > /tmp/molt-solo-rtxt.txt 2>/dev/null
    absent /tmp/molt-solo-rtxt.txt "solo_bg" "单模块资源名混淆生效"
  else
    bad "找不到单模块 AAR"
  fi
else
  bad "单模块构建失败 → /tmp/molt-regression-single.log"
fi

# 负向：有工程依赖却用 single → 必须失败
step "5b 单模块负向：有工程依赖时应当失败"
if "$GRADLEW" -p "$SAMPLE" :library:moltAarPackageRelease -PmoltForceSingle \
    --console=plain -Dorg.gradle.jvmargs=-Xmx3g > /tmp/molt-regression-single-negative.log 2>&1; then
  bad "有工程依赖的单模块模式竟然成功了（应当 fail）"
else
  if grep -q "未合并的工程依赖" /tmp/molt-regression-single-negative.log; then
    ok "跨模块引用被拦下并指名（未合并的工程依赖）"
  else
    ok "构建失败（未断言到具体文案，见日志）"
  fi
fi

# ---------------------------------------------------------------- 6. 消费方
step "6/6 独立宿主工程消费 AAR（--consumer 才跑）"
if [ "$CONSUMER" = "1" ]; then
  CONSUMER_DIR="${TMPDIR:-/tmp}/molt-consumer"
  rm -rf "$CONSUMER_DIR"
  mkdir -p "$CONSUMER_DIR/app/src/main/res/values" "$CONSUMER_DIR/gradle/wrapper"
  cp "$SAMPLE/gradlew" "$SAMPLE/gradlew.bat" "$CONSUMER_DIR/" 2>/dev/null || true
  cp "$SAMPLE"/gradle/wrapper/gradle-wrapper.* "$CONSUMER_DIR/gradle/wrapper/" 2>/dev/null || true
  cat > "$CONSUMER_DIR/settings.gradle.kts" <<'EOF'
pluginManagement { repositories { mavenLocal(); google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenLocal(); google(); mavenCentral() }
}
rootProject.name = "molt-consumer"
include(":app")
EOF
  cat > "$CONSUMER_DIR/build.gradle.kts" <<'EOF'
plugins { id("com.android.application") version "8.0.2" apply false }
EOF
  cat > "$CONSUMER_DIR/app/build.gradle.kts" <<'EOF'
plugins { id("com.android.application") }
android {
    namespace = "com.host.app"
    compileSdk = 33
    defaultConfig { applicationId = "com.host.app"; minSdk = 24; targetSdk = 33; versionCode = 1; versionName = "1.0" }
    buildTypes {
        // 关键：宿主自己开 R8。AAR 的 consumer rules 只有在这一步才被真正使用，
        // 也是唯一能自动发现"consumer rules 没写进 AAR / 语法坏了"的地方。
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // 不开签名会产出 app-release-unsigned.apk，adb install 直接拒装
            // （INSTALL_PARSE_FAILED_NO_CERTIFICATES），真机验收跑不起来
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}
dependencies { implementation("com.example.shell.lib:library:1.0.0") }
EOF
  # 宿主带一个可启动的 Activity：这样这份工程不仅能验证编译期，
  # 还能装到设备上验证"整包 AAR 的改名组件与 keep 资源在运行时是否成立"。
  cat > "$CONSUMER_DIR/app/src/main/AndroidManifest.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="@string/host_ref">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF
  mkdir -p "$CONSUMER_DIR/app/src/main/java/com/host/app"
  cat > "$CONSUMER_DIR/app/src/main/java/com/host/app/MainActivity.java" <<'EOF'
package com.host.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/**
 * 验收用的宿主 Activity。
 *
 * 它做两件只有"真的跑起来"才能验证的事：
 *   1. 读被 keep 的资源（@string/lib_name）——混淆后仍能解析
 *   2. 通过 PackageManager 找到 AAR 声明的组件（名字已被改名），并启动它
 */
public class MainActivity extends Activity {

    private static final String TAG = "molt-acceptance";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        StringBuilder report = new StringBuilder();

        // 注意：AGP 8 起 R 类不传递，宿主拿不到 library 的 R 字段；
        // 而 keep.xml 保住的是**资源名**，所以这里按名字在运行时查 id——
        // 这恰好就是 keep 规则要保证的那条契约。
        try {
            int keepId = getResources().getIdentifier("lib_name", "string", getPackageName());
            if (keepId == 0) {
                report.append("keep-resource=not-found\n");
                Log.e(TAG, "keep-resource lib_name not found at runtime");
            } else {
                String keepValue = getString(keepId);
                report.append("keep-resource=ok(").append(keepValue).append(")\n");
                Log.i(TAG, "keep-resource=ok:" + keepValue);
            }
        } catch (Throwable error) {
            report.append("keep-resource=FAILED\n");
            Log.e(TAG, "keep-resource=error", error);
        }

        try {
            PackageInfo info = getPackageManager()
                    .getPackageInfo(getPackageName(), android.content.pm.PackageManager.GET_ACTIVITIES);
            String sdkComponent = null;
            if (info.activities != null) {
                for (android.content.pm.ActivityInfo activity : info.activities) {
                    if (activity.name.startsWith("com.example.shell.lib.")) {
                        sdkComponent = activity.name;
                        break;
                    }
                }
            }
            if (sdkComponent == null) {
                report.append("sdk-component=not-found\n");
                Log.w(TAG, "sdk-component=not-found");
            } else {
                report.append("sdk-component=").append(sdkComponent).append("\n");
                Log.i(TAG, "sdk-component=" + sdkComponent);
                try {
                    startActivity(new Intent().setClassName(getPackageName(), sdkComponent));
                    report.append("sdk-start=ok\n");
                    // 成功也要打日志：脚本断言看的是 logcat，不是界面文本
                    Log.i(TAG, "sdk-start=ok");
                } catch (Throwable error) {
                    report.append("sdk-start=FAILED\n");
                    Log.e(TAG, "sdk-start=FAILED", error);
                }
            }
        } catch (Throwable error) {
            report.append("sdk-component=FAILED\n");
            Log.e(TAG, "package query failed", error);
        }

        TextView view = new TextView(this);
        view.setText(report.toString());
        view.setTextSize(14f);
        setContentView(view);
    }
}
EOF
  # 宿主引用 SDK 的 keep 资源（lib_name 在 keep.xml 里，必须能解析）
  cat > "$CONSUMER_DIR/app/src/main/res/values/strings.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="host_ref">@string/lib_name</string>
</resources>
EOF
  if "$GRADLEW" -p "$SAMPLE" :library:moltPublishAarPackageReleaseToMavenLocal \
      --console=plain -Dorg.gradle.jvmargs=-Xmx3g > /tmp/molt-regression-publish.log 2>&1; then
    # --refresh-dependencies 会重新解析 AGP 依赖，网络抖动（TLS handshake）会误报，
    # 所以失败后重试一次；两次都失败才算真失败。
    consumer_ok=0
    for attempt in 1 2; do
      if (cd "$CONSUMER_DIR" && ./gradlew :app:assembleDebug --console=plain --refresh-dependencies -Dorg.gradle.jvmargs=-Xmx2g \
          > /tmp/molt-regression-consumer.log 2>&1); then consumer_ok=1; break; fi
      if grep -q "Could not resolve\|Remote host terminated the handshake" /tmp/molt-regression-consumer.log; then
        printf '  （第 %s 次因依赖解析/网络失败，重试）\n' "$attempt"
      else
        break
      fi
    done
    if [ "$consumer_ok" = "1" ]; then
      ok "宿主工程消费 AAR 编译通过（keep 资源可解析）"
    else
      bad "宿主工程消费 AAR 失败 → /tmp/molt-regression-consumer.log"
    fi

    # 宿主开 R8 的 release：AAR 的 consumer rules 必须真的被用上。
    # 判据：SDK 的公开 API 类（宿主代码没引用）在宿主 R8 之后仍然存在——
    # 它只能靠 AAR 的 proguard.txt 活下来。
    release_ok=0
    for attempt in 1 2; do
      if (cd "$CONSUMER_DIR" && ./gradlew :app:assembleRelease --console=plain --refresh-dependencies \
          -Dorg.gradle.jvmargs=-Xmx2g > /tmp/molt-regression-consumer-release.log 2>&1); then
        release_ok=1; break
      fi
      if grep -q "Could not resolve\|Remote host terminated the handshake" /tmp/molt-regression-consumer-release.log; then
        printf '  （release 第 %s 次因依赖解析失败，重试）\n' "$attempt"
      else
        break
      fi
    done
    if [ "$release_ok" = "1" ]; then
      ok "宿主开 R8 的 release 构建通过（consumer rules 语法可用）"
      release_apk=$(ls "$CONSUMER_DIR"/app/build/outputs/apk/release/*.apk 2>/dev/null | head -1)
      if [ -n "$release_apk" ]; then
        rm -rf /tmp/molt-consumer-dex && mkdir -p /tmp/molt-consumer-dex
        (cd /tmp/molt-consumer-dex && unzip -qo "$release_apk" 'classes*.dex' 2>/dev/null)
        if strings /tmp/molt-consumer-dex/*.dex 2>/dev/null | grep -q "Lcom/example/shell/lib/SdkApi;"; then
          ok "consumer rules 生效：SDK 公开 API 类在宿主 R8 后仍然存在"
        else
          bad "SDK 公开 API 类被宿主的 R8 删掉了（consumer rules 没进 AAR 或没生效）"
        fi
      else
        bad "找不到宿主 release APK"
      fi
    else
      bad "宿主 release 构建失败 → /tmp/molt-regression-consumer-release.log"
    fi
  else
    bad "发布到 mavenLocal 失败 → /tmp/molt-regression-publish.log"
  fi
else
  printf '  （--consumer：跳过；这是唯一能证明 AAR 真能被宿主使用的检查）\n'
fi

# ---------------------------------------------------------------- AAR 真机验收
if [ "$RUNTIME" = "1" ]; then
  step "7/7 AAR 通道真机验收（--runtime）"
  # app 通道：反射 / ServiceLoader 入口（只能靠 keep 规则活下来）
  "$ROOT/scripts/runtime-acceptance.sh" --app > /tmp/molt-regression-runtime-app.log 2>&1
  app_rc=$?
  case "$app_rc" in
    0) ok "app 真机验收通过（反射 / ServiceLoader 入口）" ;;
    3) printf '  （app 真机验收跳过：%s）\n' "$(grep -m1 -E "没有已连接的设备|找不到 adb" /tmp/molt-regression-runtime-app.log)" ;;
    *) bad "app 真机验收失败 → /tmp/molt-regression-runtime-app.log" ;;
  esac

  # library 整包通道（debug 宿主）：keep 资源 / 改名组件 / provider 初始化
  "$ROOT/scripts/runtime-acceptance.sh" > /tmp/molt-regression-runtime.log 2>&1
  aar_rc=$?
  case "$aar_rc" in
    0) ok "AAR 真机验收通过（keep 资源 / 改名组件 / provider 初始化）" ;;
    3) printf '  （AAR 真机验收跳过：%s）\n' "$(grep -m1 -E "没有已连接的设备|找不到宿主 APK" /tmp/molt-regression-runtime.log)" ;;
    *) bad "AAR 真机验收失败 → /tmp/molt-regression-runtime.log" ;;
  esac

  # library 整包通道（**宿主开 R8 的 release 包**）：同样三条断言。
  # 这是唯一同时考验 consumer rules 与运行时的场景——debug 宿主根本不会跑 R8。
  runtime_host_dir="${TMPDIR:-/tmp}/molt-consumer"
  if ls "$runtime_host_dir"/app/build/outputs/apk/release/*.apk >/dev/null 2>&1; then
    "$ROOT/scripts/runtime-acceptance.sh" --release > /tmp/molt-regression-runtime-release.log 2>&1
    rel_rc=$?
    case "$rel_rc" in
      0) ok "AAR release 真机验收通过（宿主 R8 + consumer rules 下的运行时）" ;;
      3) printf '  （AAR release 真机验收跳过）\n' ;;
      *) bad "AAR release 真机验收失败 → /tmp/molt-regression-runtime-release.log" ;;
    esac
  else
    printf '  （找不到宿主 release APK，跳过 R10；先跑 --consumer）\n'
  fi

  # JAR 通道真机验收：混淆 jar 放进 Android 宿主（不应用 molt），验改名引用 + 字符串解密在 ART 上成立。
  if "$GRADLEW" -p "$SAMPLE" :jvm-consumer:assembleDebug --console=plain \
      > /tmp/molt-jvm-consumer-build.log 2>&1; then
    "$ROOT/scripts/jar-device-acceptance.sh" > /tmp/molt-regression-runtime-jar.log 2>&1
    jar_rc=$?
    case "$jar_rc" in
      0) ok "JAR 通道真机验收通过（Android 宿主引用混淆 jar：改名引用 + 字符串解密）" ;;
      3) printf '  （JAR 真机验收跳过：%s）\n' "$(grep -m1 -E "没有已连接|找不到 adb|找不到宿主" /tmp/molt-regression-runtime-jar.log)" ;;
      *) bad "JAR 通道真机验收失败 → /tmp/molt-regression-runtime-jar.log" ;;
    esac
  else
    bad "JAR 宿主 APK 构建失败 → /tmp/molt-jvm-consumer-build.log"
  fi
fi

# ---------------------------------------------------------------- 汇总
printf '\n\033[1m汇总\033[0m\n'
for line in "${RESULTS[@]}"; do printf '%s\n' "$line"; done
printf '\n  %s 通过 · %s 失败\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] || exit 1
