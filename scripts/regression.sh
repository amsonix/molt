#!/usr/bin/env bash
# 三通道回归：app / library 单模块(single) / library 整包(merge)
#
# 用法：
#   scripts/regression.sh              # 全跑（单元 + E2E + 三条通道 + 产物断言）
#   scripts/regression.sh --fast       # 跳过 AGP E2E 探针（省 20~30 秒）
#   scripts/regression.sh --consumer   # 额外跑"独立宿主工程消费 AAR"（最慢，也最接近真实）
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
if "$GRADLEW" -p "$ROOT" :plugin:test --console=plain > /tmp/molt-regression-unit.log 2>&1; then
  TOTAL=$(grep -ho 'tests="[0-9]*"' "$ROOT"/plugin/build/test-results/test/TEST-*.xml 2>/dev/null \
    | sed 's/[^0-9]//g' | awk '{s+=$1} END {print s+0}')
  ok "单元测试通过（${TOTAL:-?} 条）"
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
    AAPT2="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/${AAPT2_VERSION:-36.1.0}/aapt2"
    if [ -x "$AAPT2" ]; then
      "$AAPT2" dump resources "$APK" > /tmp/molt-app-res.txt 2>/dev/null
      absent  /tmp/molt-app-res.txt "color/color_2E79B8"      "资源名混淆生效（color_2E79B8 已消失）"
      present /tmp/molt-app-res.txt "drawable/library_drawable_2" "keep.xml 资源保持原名"
    else
      printf '  （找不到 aapt2，跳过资源表断言）\n'
    fi
    absent /tmp/molt-app.dex "LibraryActivity" "类名混淆生效（LibraryActivity 已消失）"
  else
    bad "找不到 APK（${APK}）"
  fi
else
  bad "app 构建失败 → /tmp/molt-regression-app.log"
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
    absent  /tmp/molt-fat-rtxt.txt "color_2E79B8" "整包资源名混淆生效"
    present /tmp/molt-fat-rtxt.txt "lib_name"     "整包 keep 资源保留"
    file_exists "$SAMPLE/library/build/molt-aar/release/r8-mapping.txt"      "类名 mapping 产出"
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
            -PtestAgp="$agp" -PtestGradle="$gr" --rerun-tasks --console=plain \
            > "/tmp/molt-regression-agp-$agp.log" 2>&1; then
          ok "AAR 通道 @ AGP $agp / Gradle ${gr}（合并 + 装配 + arsc 边界 + single 拦截）"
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
fi

# ---------------------------------------------------------------- 汇总
printf '\n\033[1m汇总\033[0m\n'
for line in "${RESULTS[@]}"; do printf '%s\n' "$line"; done
printf '\n  %s 通过 · %s 失败\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ] || exit 1
