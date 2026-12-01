#!/usr/bin/env bash
# 构建开销基准：量化"开了 molt 之后构建慢多少"。
#
# 为什么要这个脚本：在此之前文档里没有任何构建耗时数据，
# 用户无法回答"我 200 个模块的工程开了它会变成多少"。
# 而没有脚本的基准数据半年后就没人信 —— 所以数据必须可复跑。
#
# 两种模式：
#   1) sample 模式（默认）：A/B/C/D 四组 × 冷/增量，只用于比较各档相对成本
#   2) 外部工程模式：ABBA 四次（off/on/on/off），用于回答"我的工程开了会慢多少"
#      必须显式给出 --off-cmd 与 --on-cmd（脚本不猜你怎么接入 molt）
#
# 用法：
#   ./scripts/bench-build-overhead.sh              # sample：全部四组
#   ./scripts/bench-build-overhead.sh --quick      # sample：只跑 app 两组
#   ./scripts/bench-build-overhead.sh \\
#       --project /path/to/your/app \\
#       --task :app:assembleRelease \\
#       --off-cmd 'git checkout -- settings.gradle.kts app/build.gradle.kts' \\
#       --on-cmd  'git apply /tmp/molt-on.patch'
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
OFF_CMD=""
ON_CMD=""
TASK_APP=":app:assembleGoogleRelease"
TASK_LIB=":library:moltAarPackageRelease"
TASK_LIB_BASE=":library:assembleRelease"

while [ $# -gt 0 ]; do
  case "$1" in
    --quick) QUICK=1; shift ;;
    --task) TASK_APP="$2"; shift 2 ;;
    --project) PROJECT="$2"; shift 2 ;;
    --off-cmd) OFF_CMD="$2"; shift 2 ;;
    --on-cmd) ON_CMD="$2"; shift 2 ;;
    --out) CSV="$2"; shift 2 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

if [ -n "$PROJECT" ]; then
  TARGET="$(cd "$PROJECT" && pwd)" || { echo "无法进入 --project 目录: $PROJECT" >&2; exit 2; }
  # 用目标工程自己的 wrapper：版本与本仓库不同，借用会得到错误的 Gradle 行为
  if [ -x "$TARGET/gradlew" ]; then GRADLEW="$TARGET/gradlew"; fi
fi

# 外部工程模式：脚本**不可能**知道怎么在你的工程里开关 molt（改哪个文件、用 patch 还是属性），
# 所以必须由你给出两条命令。没给就直接报错，而不是"跑完发现四组测的是同一个构建"。
if [ -n "$PROJECT" ] && { [ -z "$OFF_CMD" ] || [ -z "$ON_CMD" ]; }; then
  cat >&2 <<'USAGE'
外部工程模式需要显式给出"关闭 / 开启 molt"两条命令，例如：

  ./scripts/bench-build-overhead.sh \
      --project /path/to/your/app \
      --task :app:assembleRelease \
      --off-cmd 'git checkout -- settings.gradle.kts app/build.gradle.kts' \
      --on-cmd  'git checkout molt-bench && git apply /tmp/molt.patch'

为什么必须显式给：脚本不知道你的工程用哪种方式接入 molt（plugins 块、apply from、
版本目录、还是 patch），猜错就会四组都测同一个构建 —— 那正是这套基准要防的假数据。
USAGE
  exit 2
fi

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

# ============ 外部工程模式：ABBA 四次（off / on / on / off） ============
if [ -n "$PROJECT" ]; then
  echo "== 外部工程 ABBA =="
  echo "  工程: $TARGET"
  echo "  任务: $TASK_APP"
  echo "  关闭: $OFF_CMD"
  echo "  开启: $ON_CMD"
  echo ""

  run_cmd_build() { # label
    local label="$1" start end ms rc
    start=$(now_ms)
    if ! ( cd "$TARGET" && eval "$GRADLEW $TASK_APP --console=plain --no-build-cache" ) \
        > "/tmp/bench-ext-$label.log" 2>&1; then
      echo "  ✗ $label 失败 → /tmp/bench-ext-$label.log" >&2
      tail -20 "/tmp/bench-ext-$label.log" >&2
      return 1
    fi
    end=$(now_ms)
    ms=$((end - start))
    echo "  $label: ${ms} ms"
    record "$label" "cold" "$ms" ""
  }

  run_phase() { # label, switch-command
    ( cd "$TARGET" && eval "$2" ) >/dev/null 2>&1
    cold
    run_cmd_build "$1"
  }

  # 预热：第一次构建包含 Gradle daemon 启动与配置缓存建立，
  # 直接计入会让第一对读数严重偏大（实测漂移可达 66%）。预热一次、不计时。
  echo "  （预热，不计时）"
  ( cd "$TARGET" && eval "$OFF_CMD" ) >/dev/null 2>&1
  ( cd "$TARGET" && eval "$GRADLEW $TASK_APP --console=plain --no-build-cache" ) >/tmp/bench-ext-warmup.log 2>&1 || true

  run_phase "off-1" "$OFF_CMD" || exit 1
  run_phase "on-1"  "$ON_CMD"  || exit 1
  run_phase "on-2"  "$ON_CMD"  || exit 1
  run_phase "off-2" "$OFF_CMD" || exit 1
  ( cd "$TARGET" && eval "$OFF_CMD" ) >/dev/null 2>&1

  echo ""
  echo "== 结果（ABBA 配对） =="
  python3 - "$CSV" <<'PY'
import csv, sys
rows = {r["config"]: int(r["ms"]) for r in csv.DictReader(open(sys.argv[1]))}
off1, on1 = rows.get("off-1"), rows.get("on-1")
on2, off2 = rows.get("on-2"), rows.get("off-2")
if None in (off1, on1, on2, off2):
    print("  数据不完整"); raise SystemExit(1)
pairs = [(off1, on1), (on2, off2)]
print(f"  {'':12}{'molt 关':>12}{'molt 开':>12}{'差值':>12}")
for i, (a, b) in enumerate(pairs, 1):
    print(f"  第 {i} 对{ '':8}{a:>10}ms{b:>10}ms{(b - a):>+11}ms")
mean_off = (off1 + off2) / 2
mean_on = (on1 + on2) / 2
drift = abs(off1 - off2) / max(off1, off2) * 100
print(f"  均值      {mean_off:>10.0f}ms{mean_on:>10.0f}ms{(mean_on - mean_off):>+11.0f}ms")
print(f"  同配置漂移: {drift:.1f}%（差值小于漂移时只能说'测不出显著开销'）")
PY
  echo ""
  echo "  明细已写入 $CSV"
  exit 0
fi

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
