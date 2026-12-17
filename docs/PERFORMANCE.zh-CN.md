# 构建开销

回答一个选型时必问、而 1.3.0 之前文档没有任何数据的问题：

> **开了 molt，构建会慢多少？**

结论先说：**在真实工程上，1.7 前的能力集测不出显著开销；该能力集在 sample 上全开约 +37%（绝对值 1 秒级）。** 1.7 的 DEX flatten 是可选的额外成本，单列在附录 B。

数据必须可复跑，否则半年后没人信 —— 复跑命令见文末。

---

## 一、测量方法

| 项 | 说明 |
|---|---|
| 度量 | 命令**墙钟时间**（`assembleRelease` 整条命令，不含 `clean`） |
| 冷构建 | 每次读数前执行 `gradlew clean` + 删除模块 `build/` 目录 |
| 增量构建 | 不清理，紧接着再跑一次（考察的是增量正确性，不是构建成本） |
| 重复 | sample 每组 3 次取**中位数**；真实工程每组 2 次、按 ABBA 顺序交替，抵消顺序偏差 |
| 缓存 | 一律 `--no-build-cache`；Gradle daemon 保持常驻 |

> 为什么真实工程要用 ABBA：两次读数之间机器状态会漂移（页缓存、Gradle 缓存预热）。
> 实测同一轮里第一对读数约 332 s、第二对约 257 s，**漂移 23%** ——
> 顺序固定的 A/B 会把漂移记到某个配置头上。ABBA 让每对里两个配置共享同一时刻的机器状态。

---

## 二、真实工程（多模块 App）

规模：多模块 + NDK + 多 flavor + Baseline Profile + Crashlytics，`assembleGoogleRelease` 约 **289 个 actionable task**。

| 顺序 | 配置 | 墙钟 | molt 任务数 |
|---|---|---|---|
| 1 | baseline（不开 molt） | 334.4 s | 0 |
| 2 | with molt | 330.8 s | **8** |
| 3 | with molt | 251.2 s | **8** |
| 4 | baseline | 263.0 s | 0 |

按 ABBA 配对：

| 对 | baseline | with molt | 差值 |
|---|---|---|---|
| 第 1 对（顺序 1 vs 2） | 334.4 s | 330.8 s | **−3.6 s（−1.1%）** |
| 第 2 对（顺序 3 vs 4） | 263.0 s | 251.2 s | −11.8 s |
| 两组均值 | 298.7 s | 291.0 s | −2.6% |

**结论**：**在 5 分钟量级的构建上，molt 的开销落在噪声里。**
两对都略微更快，但差值（1%–4%）小于同轮漂移（23%），因此正确的说法是
**"测不出显著开销"**，而不是"更快"。

> 诚实边界：单机、每组 2 次、缓存已预热。冷 CI（无 Gradle 缓存）上的绝对时间会不同，
> 但 molt 的增量成本是 **post-R8 的 dex/zip 改写**，与依赖下载无关，比例应当接近。

---

## 三、sample（小工程，用于看清各档的相对成本）

真机读机会受噪声主导，所以这里只用来比较**各配置之间**的相对关系：

| 配置 | 冷构建（中位数） | 相对基线 | 增量构建 |
|---|---|---|---|
| A 基线（molt 关闭） | 2.62 s | 1.00× | 0.99 s |
| B 轻度（junk + 资源 overlay） | 2.33 s | 0.89× | 0.69 s |
| C 全开（资源名 + 组件/View 改名 + 字符串 + assets + perturb） | **3.57 s** | **1.37×** | 0.68 s |
| D0 library 基线（`assembleRelease`） | 0.87 s | 1.00× | 0.52 s |
| D library 整包（`aarPackage` 合并 + R8） | **1.71 s** | **1.96×** | 1.13 s |

读法：

- **B 低于基线（0.89×）是噪声** —— sample 一次构建只有 1–3 秒，单次数值波动比差异还大。
  这组数据只用来回答"哪一档更贵"，不要拿它推"开了会更慢/更快"。
- **C 是全开档**，+37%（绝对值 +0.95 s）。
- **D 是 library 整包**，接近 2× —— 因为它要合并依赖 AAR、跑一次整包 R8、再做资源改名，
  比普通 `assembleRelease` 做得多。这是功能本身的工作量，不是额外损耗。
- **增量构建**：C 全开 0.68 s vs 基线 0.99 s —— 输入未变时 molt 的任务是 `UP-TO-DATE`，
  不产生额外成本。

---

## 四、复跑方式

### 4.1 sample（本仓库自带，只用来比较各档相对成本）

```bash
./scripts/bench-build-overhead.sh           # A/B/C/D 四组 × 冷/增量
./scripts/bench-build-overhead.sh --quick   # 只跑 app 两组
```

脚本会临时往 `sample/app/build.gradle` 追加 `molt { ... }` 覆盖块，退出时自动还原。

> ⚠️ **sample 单次构建只有 1–8 秒**，实测同一配置的相邻两次能差 66%。
> 它只能回答"哪一档更贵"，**不能**用来判断"开了会不会更慢"。下面的外部工程模式才有意义。

### 4.2 你自己的工程（真正有用的那个）

脚本**不可能**知道你的工程用哪种方式接入 molt（`plugins` 块、`apply from`、版本目录、还是 patch），
所以外部工程模式要求你**显式给出两条切换命令**：

```bash
./scripts/bench-build-overhead.sh \
    --project /path/to/your/app \
    --task :app:assembleRelease \
    --off-cmd 'git checkout -- settings.gradle.kts app/build.gradle.kts' \
    --on-cmd  'git apply /tmp/molt-on.patch'
```

- `--off-cmd` / `--on-cmd` 是任意 shell 片段，在 `--project` 目录下执行
- 脚本按 **off → on → on → off** 跑四次（ABBA），每次前 `clean`，并**先跑一次不计时的预热**
  （首次构建包含 daemon 启动，直接计入会让第一对读数严重偏大）
- 用目标工程**自己的** `gradlew`，不借用本仓库的 wrapper
- 结果给出逐对差值、均值和**同配置漂移**；漂移大于差值时脚本会直接说明"测不出显著开销"

缺 `--off-cmd` 或 `--on-cmd` 时脚本**直接报错退出**（exit 2），而不是跑完四组才发现
它们测的是同一个构建 —— 那正是这套基准存在的意义。

### 4.3 输出

- `build/bench-build-overhead.csv`：每行含配置 / 阶段 / 毫秒 / 机器 / JDK / Gradle / 核数
- 控制台汇总表（外部工程模式为 ABBA 配对表）

## 五、已知限制

| 限制 | 说明 |
|---|---|
| 单机单次 | 没有跨机器、跨 CI 的数据；绝对值不可移植，**只有比例可参考** |
| 未测 CI 冷缓存 | CI 上依赖下载占大头，molt 的增量部分（dex/zip 改写）与本地同量级，但未实测 |
| 未测极大 dex | 真实工程 8 个 dex / 10348 个类；更多 dex 时 post-R8 改写是线性增长，未验证上界 |
| sample 噪声大 | 1–8 秒的构建，实测同配置相邻两次可差 66%；**不要引用 sample 的倍数当结论** |
| 外部工程需自备切换命令 | 脚本不会猜你怎么接入 molt；不给 `--off-cmd`/`--on-cmd` 会直接报错 |

---

## 六、结论

1. **真实工程上，molt 的 1.7 前能力集构建开销在噪声内**（5 分钟构建，差值 1%–4%，同轮漂移 23%）。
2. **DEX flatten 是额外的 opt-in 成本**：D18 DEX +3.99%、AAB +4.08%；D15 transform 任务 +33.5%；
   sample 方法级微基准约 4×。见附录 B；默认保持 opt-in。
3. **1.7 前的 sample 全开 +37%，绝对增量约 1 秒**；整包 AAR 接近 2×，那是合并 + 整包 R8 的固有成本。
4. **增量构建零成本**：输入未变时相关任务 `UP-TO-DATE`。
5. 这些数字**不能外推到别的机器**；给自己的工程测一遍才有意义，脚本已提供。

---

## 附：控制流混淆的反混淆成本（1.4.0）

`scripts/bench-control-flow.sh [--jadx]`：同一 sample，关闭 / 开启 `dexControlFlow` 各构建一次，
用 `dexdump` 解析 DEX 基本块（CFG 节点），jadx 1.5.5 反编译作为“人类可读面”参考。

| 配置 | 指令数 | 基本块 | 分支数 | jadx Java 行 | jadx `if (` |
|---|---|---|---|---|---|
| 关闭 | 9,106 | 1,651 | 664 | 5,011 | 184 |
| 开启 | 12,692 | 3,443 | 2,456 | 7,303 | 1,122 |
| Δ | +39.4% | **+108.5%** | +270% | +45.8% | +510% |

基本块翻倍说明控制流是真的被拆开，而不是只“变长”；单方法最大增量 `MainActivity.onCreate` 20→26 块。
该指标已作为 **G29** 进 `scripts/regression.sh`（CI `runtime-smoke` / `extra-checks`）。

---

## 附 B：DEX flatten 成本（1.7.0，D3M/D18）

D18 真实工程 full-feature 的 A/B；flatten-off 路径与 D15 相同，因此使用 D15-off 作为基线：

| 指标 | 关闭 | 开启（D18） | Δ |
|---|---:|---:|---:|
| DEX 未压缩字节（8 个 DEX） | 90,682,684 | 94,302,804 | +3.99% |
| AAB 字节 | 92,019,922 | 95,772,959 | +4.08% |
| universal APK 字节 | 88,551,150 | 92,303,086 | +4.24% |
| 全部 DEX 指令数 | 6,208,355 | 8,163,509 | +31.49% |
| 基本块 | 1,437,160 | 2,667,681 | +85.62% |
| if/goto 分支 | 763,738 | 1,800,589 | +135.76% |
| packed + sparse switch | 6,615 | 198,909 | +192,294 |

全部 DEX 数字由 `dexdump`/`scripts/dex_cfg.py` 汇总 8 个 DEX；该脚本不把 switch payload 目标
计入基本块/分支，因此 CFG 增量是下界。共 91,579 个 flatten 成功方法（共享 45,672 + 分区
45,907）；D3M 通过分区派发恢复 8,258 个 constant-precision 方法（constant-precision
10,540→2,283），新增 +216,078 指令、+136,283 块、+113,578 分支、+22,680 switch。全部成功
方法静态增量约 +21.35 指令/方法、+2.10 switch/方法。

D3J 的 D15 `--profile` 快照为 1m38.35s（off）→2m11.26s（on）；D18 未另做 profile。Pixel 4
D15 受控启动中位为 774.5ms off（n=10）/779ms on（n=15）；D18-on 安装后实测 685ms（n=5），
不是受控 off/on 对照。D18 两种构建均通过全类 ART verify，无 FATAL/VerifyError。

方法级微基准（sample，D18）：1,000,000 次 `FlattenProbe.sum(6)` 与
`FlattenProbe.classify((i&15)-8)` 循环（共 2M 次调用）在默认构建中位 15ms、flatten-on
60ms；两侧累计值相同。这是紧凑夹具上的结果，不代表应用启动或所有方法的比例。详细设置、
class CFF 对照与 jadx 反编译错误见 [design/DEX-FLATTEN.zh-CN.md §6](design/DEX-FLATTEN.zh-CN.md)。
