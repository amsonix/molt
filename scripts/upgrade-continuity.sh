#!/usr/bin/env bash
# 升级连续性验证：上一次发布产出的 r8-mapping.txt 能不能钉住已分配的名字。
#
# 为什么重要：名字来自 R8 分配，新增代码可能让它重新分配；一旦上一版发布出去的
# 名字变了，消费方崩溃栈 / 埋点 / 反射配置里写死的名字全部失效。
# `aarPackage.mappingFile` 就是钉住它们的机制（在 R8 规则首行写 `-applymapping`）。
#
# 做法：
#   1) 基线构建，拿真实 mapping M1
#   2) 从 M1 派生 M2，把其中一个**成员名**改成一个不会自然出现的哨兵
#   3) 用 M2 重新构建 —— 哨兵必须出现、原成员名必须消失（证伪点）
#   4) 对照：不带 mapping 再构建一次 —— 哨兵必须消失
#
# 局限（诚实说明）：sample 里所有类都被 keep，R8 不分配**类名**，所以这里只能
# 用成员名做哨兵。真实用户场景里被改的是类名，机制是同一条 `-applymapping`。
#
# 用法：scripts/upgrade-continuity.sh
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SAMPLE="$ROOT/sample"
GRADLEW="$ROOT/gradlew"
WORK="${TMPDIR:-/tmp}/molt-upgrade-continuity.$$"
AAR="$SAMPLE/library/build/molt-aar/release/library-1.0.0.aar"
MAPPING="$SAMPLE/library/build/molt-aar/release/r8-mapping.txt"
SENTINEL="moltpinnedprobe"
ORIGINAL="void readStyleable(android.content.Context,android.util.AttributeSet) -> a"

cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT
mkdir -p "$WORK"

fail() { printf '  \033[31m✗\033[0m %s\n' "$1"; exit 1; }
ok()   { printf '  \033[32m✓\033[0m %s\n' "$1"; }

build() { # <日志文件> [额外参数...]
  local log="$1"; shift
  "$GRADLEW" -p "$SAMPLE" :library:moltAarPackageRelease --console=plain \
    -Dorg.gradle.jvmargs=-Xmx3g --rerun-tasks "$@" > "$log" 2>&1
}

# 从 AAR 的 classes.jar 里读某个类的可打印字符串
class_strings() { # <内部类路径>
  unzip -p "$AAR" classes.jar > "$WORK/classes.jar" || return 1
  unzip -p "$WORK/classes.jar" "$1" 2>/dev/null | strings
}

echo "== 升级连续性验证（aarPackage.mappingFile / -applymapping）=="

echo "[1/4] 基线构建（不带 mapping）"
build "$WORK/build1.log" || { tail -20 "$WORK/build1.log"; fail "基线构建失败"; }
[ -f "$MAPPING" ] || fail "缺少 $MAPPING"
cp "$MAPPING" "$WORK/m1.txt"
ok "基线 mapping：$(wc -l < "$WORK/m1.txt" | tr -d ' ') 行"

echo "[2/4] 从 M1 派生 M2：把一个成员名钉成哨兵 $SENTINEL"
python3 - "$WORK/m1.txt" "$WORK/m2.txt" "$ORIGINAL" "$SENTINEL" <<'PY'
import sys, pathlib
src, dst, original, sentinel = sys.argv[1:5]
text = pathlib.Path(src).read_text(encoding="utf-8")
pinned = text.replace(original, original.rsplit(" -> ", 1)[0] + " -> " + sentinel)
if pinned == text:
    print("  !! 没在 M1 里找到目标成员，sample 结构可能变了")
    sys.exit(3)
pathlib.Path(dst).write_text(pinned, encoding="utf-8")
PY
[ $? -eq 0 ] || fail "派生 M2 失败"
ok "M2 已生成"

echo "[3/4] 用 M2 构建：哨兵必须出现、原成员名必须消失"
build "$WORK/build2.log" -PmoltUpgradeMapping="$WORK/m2.txt" ||
  { tail -20 "$WORK/build2.log"; fail "带 mapping 的构建失败"; }
view_strings="$(class_strings com/example/shell/lib/LibraryView.class)"
grep -q "$SENTINEL" <<< "$view_strings" ||
  fail "哨兵没生效：applymapping 没有把成员名钉住"
! grep -q "readStyleable" <<< "$view_strings" ||
  fail "原成员名仍然存在：applymapping 被忽略"
ok "applymapping 生效（$SENTINEL 已替换 readStyleable）"

echo "[4/4] 对照：不带 mapping 重新构建，哨兵必须消失"
build "$WORK/build3.log" || { tail -20 "$WORK/build3.log"; fail "对照构建失败"; }
view_strings="$(class_strings com/example/shell/lib/LibraryView.class)"
if grep -q "$SENTINEL" <<< "$view_strings"; then
  fail "对照里仍有哨兵：说明第 3 步的命中不是由 mapping 造成的"
fi
# 不带 mapping 时 R8 会自己分配短名（readStyleable -> a），所以原名也会消失；
# 用新产出的 mapping 判断"成员回到了 R8 的默认分配"才是正确判据。
cp "$MAPPING" "$WORK/m3.txt"
if grep -q "$SENTINEL" "$WORK/m3.txt"; then
  fail "对照的 mapping 里仍有哨兵"
fi
grep -q "void readStyleable" "$WORK/m3.txt" ||
  fail "对照的 mapping 里找不到该成员，说明取样有问题"
ok "对照符合预期（不带 mapping 时回到 R8 自己的分配）"

echo
echo "  结论：mappingFile → -applymapping 的接线成立，且可证伪。"
echo "  未覆盖：真实场景里的**类名**漂移（sample 全部类被 keep，R8 不分配类名）。"
