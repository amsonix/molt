#!/usr/bin/env bash
# 变异检验：故意改坏代码，看测试是否变红。
# 用法：scripts/mutation-check.sh [--full]
#   --full 每个变异都跑全部测试（慢）；默认只跑相关测试类。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
GRADLEW="$ROOT/gradlew"
MODE="${1:-}"
LOGDIR="${TMPDIR:-/tmp}/molt-mutation"
mkdir -p "$LOGDIR"

PASS_KILLED=0
SURVIVED=0
declare -a REPORT=()

mutate() { # <name> <file> <python-replace-old> <python-replace-new> <test-filter>
  local name="$1" file="$2" old="$3" new="$4" filter="$5"
  printf '\n\033[1m▶ %s\033[0m  (%s)\n' "$name" "$file"
  python3 - "$file" "$old" "$new" <<'PY'
import sys, pathlib
path, old, new = sys.argv[1], sys.argv[2], sys.argv[3]
p = pathlib.Path(path)
t = p.read_text(encoding="utf-8")
if old not in t:
    print("  !! 变异目标未找到，跳过"); sys.exit(3)
p.write_text(t.replace(old, new, 1), encoding="utf-8")
PY
  if [ $? -ne 0 ]; then
    REPORT+=("  ⚠️  $name 未匹配，跳过")
    git checkout -- "$file"
    return
  fi

  local args=(:plugin:test --console=plain)
  [ -n "$filter" ] && args+=(--tests "$filter")
  if "$GRADLEW" "${args[@]}" > "$LOGDIR/$name.log" 2>&1; then
    echo -e "  \033[31m存活\033[0m —— 改坏了代码但测试仍然通过"
    REPORT+=("  ❌ 存活  $name")
    SURVIVED=$((SURVIVED + 1))
  else
    echo -e "  \033[32m被杀死\033[0m"
    REPORT+=("  ✅ 杀死  $name")
    PASS_KILLED=$((PASS_KILLED + 1))
  fi
  git checkout -- "$file"
}

echo "=== 变异检验（默认只跑相关测试类；--full 跑全量）==="
FULL=""
[ "$MODE" = "--full" ] && FULL="1"

T_MERGE="*AarPackageMergeTest*"
T_COMPONENT="*AarComponentRenameTest*"
T_R8="*AarR8RulesTest*"
T_MAPPING="*AarR8MappingTest*"
T_KEEP="*Keep*Test*"
T_NAMING="*ObfuscateNaming*"
T_ALL=""

mutate "冲突永不报错（FAIL 策略失效）" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/aar/AarPackageMerger.kt \
  '        if (policy == AarResourceConflictPolicy.FIRST_WINS) {
            report.overridden("$what ${key}：$sourceLabel 的版本被更高优先级条目覆盖")
            return
        }' \
  '        if (true) {
            report.overridden("$what ${key}：$sourceLabel 的版本被更高优先级条目覆盖")
            return
        }' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_MERGE")"

mutate "不重映射依赖模块的 R 引用" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/aar/AarPackageMerger.kt \
  '                val bytes = AarRClassRemapper.remap(raw, rRenames)' \
  '                val bytes = raw' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_MERGE")"

mutate "keep 规则不起作用（全部混淆）" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/keep/KeepFilter.kt \
  '        keepRules.none { rule -> matches(rule.type, rule.name, type, name) }' \
  '        true' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_KEEP")"

mutate "keep 验包永远成功" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/keep/ResourceTableKeepVerifier.kt \
  '        if (required.isEmpty()) return Result(emptyList(), emptyList())' \
  '        if (true) return Result(emptyList(), emptyList())' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_KEEP")"

mutate "R8 mapping 解析恒为空" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/aar/AarR8Mapping.kt \
  '    fun parse(file: File): Map<String, String> {' \
  '    fun parse(file: File): Map<String, String> {
        if (true) return emptyMap()' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_MAPPING")"

mutate "namespace 指纹恒定（跨包撞名防护失效）" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/util/ObfuscateNaming.kt \
  '    fun namespaceFingerprint(namespace: String): String {' \
  '    fun namespaceFingerprint(namespace: String): String {
        if (true) return "zz"' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_NAMING")"

mutate "改名后不重写 R.txt" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/bundle/AarResourceRenamer.kt \
  '                            originalPath == "R.txt" -> rewriteRTxt(bytes, result)' \
  '                            originalPath == "R.txt.never" -> rewriteRTxt(bytes, result)' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_ALL")"

mutate "组件排除名单失效（excludePatterns 不传下去）" \
  plugin/src/main/kotlin/io/github/amsonix/molt/internal/aar/AarComponentRename.kt \
  '                componentExcludePatterns,' \
  '                emptyList(),' \
  "$([ -n "$FULL" ] && echo "$T_ALL" || echo "$T_COMPONENT")"

printf '\n\033[1m结果\033[0m\n'
for line in "${REPORT[@]}"; do printf '%s\n' "$line"; done
printf '\n  杀死 %s · 存活 %s\n' "$PASS_KILLED" "$SURVIVED"
[ "$SURVIVED" -eq 0 ] || exit 1
