#!/usr/bin/env bash
# 控制流混淆的反混淆成本指标（P1 判据 4）。
#
# 指标：
#   1) DEX 层：指令数 / 基本块数（CFG 节点）/ 分支数（dexdump 解析，见 scripts/dex_cfg.py）
#   2) jadx 层（可选）：反编译 Java 行数与 `if (` 数量，作为“人类可读面”参考
#
# 用法：
#   scripts/bench-control-flow.sh            # 关/开各构建一次 + 统计
#   scripts/bench-control-flow.sh --skip-build   # 复用已构建的 on 包，只补 off 包
#   scripts/bench-control-flow.sh --jadx         # 额外跑 jadx（较慢）
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SAMPLE="$ROOT/sample"
GRADLEW="$ROOT/gradlew"
APK="$SAMPLE/app/build/intermediates/apk/moltObfuscateTransformApkGoogleRelease/app-google-release.apk"
SKIP_BUILD=0
RUN_JADX=0
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --jadx) RUN_JADX=1 ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "unknown arg: $arg"; exit 2 ;;
  esac
done

SDK_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
DEXDUMP=$(ls -d "$SDK_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -1)dexdump
[ -x "$DEXDUMP" ] || { echo "找不到 dexdump（设置 ANDROID_HOME）" >&2; exit 3; }

build() { # <off|on>
  local mode="$1"
  if [ "$mode" = "off" ]; then
    "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease -PnoControlFlow \
        --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain -q
  else
    "$GRADLEW" -p "$SAMPLE" :app:moltObfuscateTransformApkGoogleRelease \
        --rerun-tasks --no-build-cache -Dorg.gradle.jvmargs=-Xmx3g --console=plain -q
  fi
}

if [ "$SKIP_BUILD" = "0" ]; then
  echo "构建 off / on 两个 APK …"
  build off || { echo "off 构建失败" >&2; exit 1; }
  cp "$APK" /tmp/molt-cf-off.apk
  build on || { echo "on 构建失败" >&2; exit 1; }
  cp "$APK" /tmp/molt-cf-on.apk
else
  [ -f /tmp/molt-cf-off.apk ] || { echo "--skip-build 需要 /tmp/molt-cf-off.apk" >&2; exit 2; }
  cp "$APK" /tmp/molt-cf-on.apk 2>/dev/null || true
fi

for mode in off on; do
  unzip -p "/tmp/molt-cf-$mode.apk" classes.dex > "/tmp/molt-cf-$mode.dex" 2>/dev/null \
    || { echo "解包 classes.dex 失败：$mode" >&2; exit 1; }
  "$DEXDUMP" -d "/tmp/molt-cf-$mode.dex" 2>/dev/null \
    | python3 "$ROOT/scripts/dex_cfg.py" > "/tmp/molt-cf-$mode.json"
done

if [ "$RUN_JADX" = "1" ] && command -v jadx >/dev/null 2>&1; then
  for mode in off on; do
    rm -rf "/tmp/molt-jadx-$mode"
    jadx --no-res --no-debug-info -d "/tmp/molt-jadx-$mode" "/tmp/molt-cf-$mode.apk" >/dev/null 2>&1 || true
  done
fi

python3 - "$RUN_JADX" <<'PY'
import json, os, sys
run_jadx = sys.argv[1] == "1"
off = json.load(open("/tmp/molt-cf-off.json"))["totals"]
on = json.load(open("/tmp/molt-cf-on.json"))["totals"]

def jadx_stats(mode):
    root = f"/tmp/molt-jadx-{mode}"
    lines = ifs = 0
    for dirpath, _, files in os.walk(root):
        for f in files:
            if not f.endswith(".java"):
                continue
            try:
                text = open(os.path.join(dirpath, f), encoding="utf-8", errors="replace").read()
            except OSError:
                continue
            lines += text.count("\n") + 1
            ifs += text.count("if (")
    return lines, ifs

print()
print(f"{'config':6} {'insns':>7} {'blocks':>7} {'branches':>8}", end="")
if run_jadx:
    print(f" {'jadx_lines':>10} {'jadx_if':>8}", end="")
print()
rows = {}
for mode, data in (("off", off), ("on", on)):
    jl = ji = 0
    if run_jadx:
        jl, ji = jadx_stats(mode)
    rows[mode] = (data, jl, ji)
    print(f"{mode:6} {data['insns']:7d} {data['blocks']:7d} {data['branches']:8d}", end="")
    if run_jadx:
        print(f" {jl:10d} {ji:8d}", end="")
    print()

delta_insns = on["insns"] - off["insns"]
delta_blocks = on["blocks"] - off["blocks"]
print(f"\nΔ insns={delta_insns:+d}  Δ blocks={delta_blocks:+d}  "
      f"({delta_blocks / max(off['blocks'], 1) * 100:+.1f}% blocks)")

# 单方法 delta：只看块数增加最多的 10 个
off_methods = {m["method"]: m for m in json.load(open("/tmp/molt-cf-off.json"))["methods"]}
on_methods = {m["method"]: m for m in json.load(open("/tmp/molt-cf-on.json"))["methods"]}
deltas = []
for name, m in on_methods.items():
    before = off_methods.get(name)
    if before:
        deltas.append((m["blocks"] - before["blocks"], name, before["blocks"], m["blocks"]))
deltas.sort(reverse=True)
print("\ntop block deltas:")
for d, name, b, a in deltas[:10]:
    print(f"  {d:+4d}  {b:4d} -> {a:4d}  {name}")

if on["blocks"] <= off["blocks"] or on["insns"] <= off["insns"]:
    print("\nFAIL: 开启控制流后 CFG/指令数没有增加", file=sys.stderr)
    sys.exit(1)
print("\nPASS: 控制流混淆确实增加了 CFG 节点与指令数")
PY
