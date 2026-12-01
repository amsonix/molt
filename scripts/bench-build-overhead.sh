#!/usr/bin/env bash
# 构建开销基准：量化"开了 molt 之后构建慢多少"。
#
# 为什么要这个脚本：在此之前文档里没有任何构建耗时数据，
# 用户无法回答"我 200 个模块的工程开了它会变成多少"。
# 而没有脚本的基准数据半年后就没人信 —— 所以数据必须可复跑。
#
# 用法：
#   ./scripts/bench-build-overhead.sh              # 全部四组 × 冷/热
#   ./scripts/bench-build-overhead.sh --quick      # 只跑 app 两组（快）
#   ./scripts/bench-build-overhead.sh --task :app:assembleGoogleRelease
#
# 输出：build/bench-build-overhead.csv + 控制台表格
#
# 环境说明：结果与机器强相关。脚本会把 CPU / 内存 / JDK / Gradle 版本一起写进 CSV，
# 换机器时请重新跑，不要沿用别人的数字。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLEW="$ROOT/gradlew"
SAMPLE="$ROOT/sample"
TARGET="$SAMPLE"
OUT_DIR="$ROOT/build"
CSV="$OUT_DIR/bench-build-overhead.csv"
QUICK=0
REPS="${REPS:-3}"
PROJECT=""
TASK_APP=":app:assembleGoogleRelease"
TASK_LIB=":library:moltAarPackageRelease"
TASK_LIB_BASE=":library:assembleRelease"

while [ $# -gt 0 ]; do
  case "$1" in
    --quick) QUICK=1; shift ;;
    --task) TASK_APP="$2"; shift 2 ;;
    --project) PROJECT="$2"; shift 2 ;;
    --out) CSV="$2"; shift 2 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

if [ -n "$PROJECT" ]; then TARGET="$(cd "$PROJECT" && pwd)"; fi

mkdir -p "$(dirname "$CSV")"

now_ms() { python3 -c 'import time;print(int(time.time()*1000))'; }

machine_info() {
  python3 - <<'PY'
import platform, subprocess, os
cores = os.cpu_count()
mem = "?"
try:
    mem = subprocess.check_output(["sysctl", "-n", "hw.memsize"], text=True).strip()
    mem = f"{int(mem) // (1024**3)}GB"
except Exception:
    try:
        with open("/proc/meminfo") as f:
            for line in f:
                if line.startswith("MemTotal"):
                    mem = f"{int(line.split()[1]) // (1024**2)}GB"
                    break
    except Exception:
        pass
print(f"{platform.system()} {platform.machine()} cores={cores} mem={mem}")
PY
}

jdk_version() {
  java -version 2>&1 | head -1 | sed 's/.*"\(.*\)".*/\1/'
}

gradle_version() {
  grep -o 'gradle-[0-9.]*-' "$SAMPLE/gradle/wrapper/gradle-wrapper.properties" 2>/dev/null \
    | sed 's/gradle-//; s/-//' | head -1
}

# 写入或覆盖某个 molt 开关：
#   set_switch <profile-dir> <file> <key>=<value> ...
# 做法：在 sample 的 build.gradle 末尾追加一段 `molt { ... }`（Gradle 允许重复配置块），
# 基准跑完后由 trap 还原备份。
apply_overrides() {
  local file="$1"; shift
  {
    echo ""
    echo "// ---- bench-build-overhead.sh 临时覆盖 ----"
    echo "molt {"
    for kv in "$@"; do
      echo "    $kv"
    done
    echo "}"
  } >> "$file"
}

restore_backups() {
  for bak in "$SAMPLE/app/build.gradle.benchbak" "$SAMPLE/library/build.gradle.benchbak"; do
    [ -f "$bak" ] && mv -f "$bak" "${bak%.benchbak}"
  done
}
trap restore_backups EXIT

record() { # name, phase, ms, extra
  printf '%s,%s,%s,%s,%s,%s,%s,%s\n' "$1" "$2" "$3" "$MACHINE" "$JDK" "$GRADLE_VER" "$CORES" "${4:-}" >> "$CSV"
}

# 跑 REPS 次取中位数：sample 太小（单次构建约 2-4 秒），单次读数噪声很大。
run_once() { # config, phase, task
  local config="$1" phase="$2" task="$3"
  local -a samples=()
  local i start end ms
  for i in $(seq 1 "$REPS"); do
    # 冷构建每次都要真正清干净：不清的话第 2、3 次跑的是增量，读数会被严重低估。
    if [ "$phase" = "cold" ]; then cold; fi
    start=$(now_ms)
    if ! "$GRADLEW" -p "$TARGET" "$task" --console=plain --no-build-cache \
        -Dorg.gradle.jvmargs=-Xmx3g > "/tmp/bench-$config-$phase-$i.log" 2>&1; then
      echo "  ✗ $config/$phase 失败 → /tmp/bench-$config-$phase-$i.log" >&2
      tail -20 "/tmp/bench-$config-$phase-$i.log" >&2
      return 1
    fi
    end=$(now_ms)
    samples+=("$((end - start))")
  done
  ms=$(printf '%s\n' "${samples[@]}" | sort -n | awk '{a[NR]=$1} END{if(NR%2)print a[(NR+1)/2]; else print int((a[NR/2]+a[NR/2+1])/2)}')
  echo "  $config/$phase: ${ms} ms  (样本: ${samples[*]})"
  record "$config" "$phase" "$ms" "median of ${REPS}; samples=${samples[*]}"
  echo "$ms"
}

cold() {
  "$GRADLEW" -p "$TARGET" clean --console=plain -q > /dev/null 2>&1
  [ "$TARGET" = "$SAMPLE" ] && rm -rf "$SAMPLE/app/build" "$SAMPLE/library/build" 2>/dev/null
  return 0
}

MACHINE="$(machine_info)"
JDK="$(jdk_version)"
GRADLE_VER="$(gradle_version)"
CORES="$(python3 -c 'import os;print(os.cpu_count())')"

echo "== 构建开销基准 =="
echo "  机器: $MACHINE"
echo "  JDK : $JDK   Gradle: $GRADLE_VER"
echo "  CSV : $CSV"
echo ""

echo "config,phase,ms,machine,jdk,gradle,cores,note" > "$CSV"

APP_GRADLE="$SAMPLE/app/build.gradle"
LIB_GRADLE="$SAMPLE/library/build.gradle"
cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
[ -f "$LIB_GRADLE" ] && cp "$LIB_GRADLE" "$LIB_GRADLE.benchbak"

# ---- A. 基线：关闭 molt ----
echo "-- A 基线（molt 关闭）"
restore_backups
cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
apply_overrides "$APP_GRADLE" "enabled.set(false)"
cold "$TASK_APP"; run_once "A-baseline" "cold" "$TASK_APP" > /dev/null
run_once "A-baseline" "warm" "$TASK_APP" > /dev/null

if [ "$QUICK" = "0" ]; then
  # ---- B. 轻度：只 junk + overlay ----
  echo "-- B 轻度（junk + 资源 overlay）"
  restore_backups; cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
  apply_overrides "$APP_GRADLE" \
    "componentRename.enabled.set(false)" \
    "viewRename.enabled.set(false)" \
    "stringEncrypt.enabled.set(false)" \
    "dexPerturb.enabled.set(false)" \
    "assetsEncrypt.enabled.set(false)" \
    "bundleResourceObfuscate.obfuscateApk.set(false)"
  cold "$TASK_APP"; run_once "B-light" "cold" "$TASK_APP" > /dev/null
  run_once "B-light" "warm" "$TASK_APP" > /dev/null

  # ---- C. 全开（sample 现有配置）----
  echo "-- C 全开"
  restore_backups; cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
  cold "$TASK_APP"; run_once "C-full" "cold" "$TASK_APP" > /dev/null
  run_once "C-full" "warm" "$TASK_APP" > /dev/null

  # ---- D. library 通道：先测不开 molt 的 assembleRelease 作基线 ----
  echo "-- D0 library 基线（molt 关闭）"
  restore_backups; cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
  apply_overrides "$APP_GRADLE" "enabled.set(false)"
  cold "$TASK_LIB_BASE"; run_once "D0-lib-baseline" "cold" "$TASK_LIB_BASE" > /dev/null
  run_once "D0-lib-baseline" "warm" "$TASK_LIB_BASE" > /dev/null

  echo "-- D 整包 AAR（aarPackage）"
  restore_backups; cp "$APP_GRADLE" "$APP_GRADLE.benchbak"
  cold "$TASK_LIB"; run_once "D-aarPackage" "cold" "$TASK_LIB" > /dev/null
  run_once "D-aarPackage" "warm" "$TASK_LIB" > /dev/null
fi

restore_backups

echo ""
echo "== 结果 =="
python3 - "$CSV" <<'PY'
import csv, sys
rows = list(csv.DictReader(open(sys.argv[1])))
if not rows:
    print("  无数据"); raise SystemExit
base = {r["phase"]: int(r["ms"]) for r in rows if r["config"] == "A-baseline"}
lib_base = next((int(r["ms"]) for r in rows if r["config"] == "D0-lib-baseline" and r["phase"] == "cold"), None)
print(f"  {'配置':<14}{'冷构建':>12}{'相对基线':>12}{'增量构建':>12}")
for cfg in dict.fromkeys(r["config"] for r in rows):
    cold = next((int(r["ms"]) for r in rows if r["config"] == cfg and r["phase"] == "cold"), None)
    warm = next((int(r["ms"]) for r in rows if r["config"] == cfg and r["phase"] == "warm"), None)
    ratio = ""
    ref = lib_base if cfg.startswith("D") else base.get("cold")
    if cold and ref:
        ratio = f"{cold / ref:.2f}x"
    print(f"  {cfg:<14}{(str(cold) + ' ms') if cold else '-':>12}{ratio:>12}{(str(warm) + ' ms') if warm else '-':>12}")
PY
echo ""
echo "  明细已写入 $CSV"
