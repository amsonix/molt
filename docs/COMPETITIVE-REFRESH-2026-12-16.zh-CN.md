# molt 1.6.0 竞品能力刷新（2026-12-16）

> **数据日期**：2026-12-16。  
> **方法**：竞品只取官方产品页、官方仓库、官方文档和官方发布说明；闭源产品无法验证的内部实现标为“未公开”。  
> **molt 列**：来自仓库内 1.6.0 文档与 2026-12-16 真实工程全功能验证记录，不使用未公开信息。  
> **边界**：竞品版本和功能会变化；本笔记是新快照，若与旧版 `COMPETITIVE-ANALYSIS.zh-CN.md` 的旧快照冲突，以本笔记引用的官方来源为准。

## 1. 结论先行

1. **molt 仍在 L2（构建期深度混淆）**，不是 DexGuard 或国内加固的 L3（运行时 VMP / RASP / native）替代品。这两类不是同层竞争。
2. 在 L2 中，molt 的差异点是**覆盖面 + 工程化 + 可验证性**：同一套 DSL 覆盖 APK/AAB/AAR/JAR，资源名、字符串、assets/res-raw、类/组件改名和控制流组合，并且有单测、产物断言、AGP 矩阵和真实工程验证。这些证据比多数开源竞品完整。
3. 在**纯对抗强度**上，DexGuard 仍领先：代码虚拟化、类/资源/字符串/资产加密、RASP、native add-on 等商业能力不是 molt 当前范围。molt 的字符串解密器和每类 key 仍在 dex，不能把它当成白盒。
4. 与开源竞品比：
   - **StringFogPro** 是重要的字符串加密竞品：class 层 ASM、AES/XOR/自定义、ConstantValue 通道、per-string key；但当前定位是字符串加密，不是完整资源/控制流套件。
   - **Codename One Hardening** 也覆盖类/成员改名、字符串加密和控制流转换，但面向跨平台应用，和 Android 专属的资源/四通道不是同一产品形态。
   - **AndResGuard** 只剩活跃的社区 fork；**AabResGuard** 已归档；**Obfuscapk** 已归档。资源工具是单维度竞品。
5. **建议定位**：不是“比 DexGuard 更强”，而是“**开源、构建期、可验证、面向工程落地的 Android L2 混淆套件**”。需要对抗专业逆向、Frida/动态调试和大规模运行时篡改时，仍应选择 DexGuard 或国内 L3 加固。

## 2. 外部事实刷新

| 产品 | 2026-12-16 官方状态 | 关键能力（官方口径） |
|---|---|---|
| **DexGuard** | 商业产品，持续发布 | 官方产品页列出的能力包括 data encryption、control flow obfuscation、code virtualization、name obfuscation；官方发现页还列出 reflection/virtualization、RASP checks（模拟器/root/证书/hook 检测等）。官方资料同时描述资源名、资源文件、asset、XML attribute 和 native library 相关保护；app bundles 自 8.3 起支持，9.1 继续改进。 |
| **AndResGuard** | 原 WeChat 项目处于旧状态；当前活跃实现是社区 fork `lalakii/AndResGuard` | APK 资源混淆；社区 fork 2.0.4（2026-09-24）适配 Gradle 8.14.5 / AGP 8.13.2，支持 v3/v4 签名。AAB 不在其主定位。 |
| **AabResGuard** | **已归档**（2025-04-08） | AAB 资源混淆/体积优化，原项目已只读；没有 class/string/CFF 能力。 |
| **Obfuscapk** | **已归档**（2024-07-27） | 研究型黑盒 Android APK 混淆工具；不是 AAB 或现代 AGP 工程化方案。 |
| **StringFogPro** | 活跃（官方 README 更新于 2026-11） | class 层 ASM 字符串字面量加密，支持 APK/AAR、Java/Kotlin、AES/XOR/自定义算法、ConstantValue 通道、per-string key、包范围过滤；README 自述 24/24 tests。当前不是资源/CFF 套件。 |
| **Codename One Hardening** | Codename One 企业能力层，官方文档持续维护 | 官方文档称其在跨平台构建前统一做类/成员改名、字符串加密和控制流转换。不是 Android 资源/四通道工具。 |
| **R8** | Google/AGP 内置，活跃 | shrink、优化、类/成员改名、资源收缩；不是资源名/字符串/资产加密或 CFF 产品。 |

## 3. 多维度矩阵

符号：● 有明确官方能力；◐ 部分/有限/受配置或上限影响；○ 不做或不在该产品定位；? 本次官方资料未能确认。

| 维度 | molt 1.6.0 | DexGuard | Codename One Hardening | StringFogPro | AndResGuard | AabResGuard | Obfuscapk | R8 |
|---|---|---|---|---|---|---|---|---|
| 类/方法/字段改名 | ● | ● | ● | ○ | ○ | ○ | ◐ | ●（基线） |
| 组件 / View / Kotlin Metadata 改名 | ● | ? | ? | ○ | ○ | ○ | ? | ○ |
| 资源名 / arsc / styleable / style | ● APK+AAB | ● 资源名/资源文件/XML attr | ? | ○ | ● APK | ● AAB（归档） | ◐ | ◐ resource shrink |
| 字符串加密 | ● class 层，ChaCha20，per-class key，可选 per-site，ConstantValue | ● data encryption / strings | ● | ● class 层，AES/XOR/自定义，ConstantValue，per-string key | ○ | ○ | ◐ | ○ |
| assets / raw 加密 | ● assets + res/raw；有边界（见下） | ● asset/resource/native encryption | ○ | ○ | ○ | ○ | ? | ○ |
| 控制流 / CFF | ◐ class 层 CFF 生产化；DEX flatten 有内部 D1 安全切片与 D2 覆盖（throw + 框架类层次；真实工程 APK ART 验证通过，覆盖保守、未暴露）；默认上限 500 方法 | ● control-flow / code virtualization | ● control-flow transforms | ○ | ○ | ○ | ? | ○ |
| VMP / 代码虚拟化 | ○ | ● | ○ | ○ | ○ | ○ | ○ | ○ |
| RASP / 反调试 / 反篡改 | ○ | ● | ○ | ○ | ○ | ○ | ○ | ○ |
| native `.so` 保护 | ○ | ●（NDK add-on） | ○ | ○ | ○ | ○ | ○ | ○ |
| 产物通道 | APK/AAB/AAR/JAR | APK/AAB（AAR/JAR 本次未逐项确认） | 跨平台应用构建产物 | APK/AAR | APK | AAB | APK | APK/AAB |
| 工程化 / AGP 兼容 | ● 8.0.2–9.3.1 矩阵、Baseline/Crashlytics、真实工程 | ● 商业工具链 | ● 企业框架 | ◐ 字符串插件 | ◐ 社区 fork | ○ 归档 | ○ | ● 官方 |
| 可验证性 / 公开测试证据 | ● 单测/产物断言/真机/矩阵/真实工程 | ○ 商业黑盒，公开细节有限 | ? | ◐ README 自述 24/24 | ○ | ○ | ○ | ● 官方测试 |
| 维护与许可 | 活跃，Apache-2.0 | 商业，付费支持 | 企业框架 | 活跃，开源 | 社区 fork 活跃；上游旧 | 归档 | 归档 | 官方 |

## 4. molt 1.6.0 的真实工程证据与边界

2026-12-16 在真实多模块工程上开启全部 opt-in 能力（APK + AAB，Pixel 4 / Android 13 与 OnePlus / Android 16）：

- `cff`：500 个方法平坦化（候选 5043，达到默认上限）；28 个含循环方法。
- per-site：9 个调用点；`obfuscateAttrNames`：2231 个 attr。
- Junk Activity：5 个并合并 Manifest。
- 字符串自检：6499 条已加密明文中 141 条仍有残留；3 条 ConstantValue 仍在 `static_values`（默认 `warn`）。
- 动态 `getIdentifier`：扫描 57 个资源名，保留 36 个，21 个无法反查类型。
- res/raw：1 个文件加密；仍有 1 处 `openRawResource(int, TypedValue)` 未改写。
- Crashlytics 合并 mapping 的 upload task 接线、Baseline Profile `.prof/.profm` 同步均已确认。
- APK/AAB 都在真机启动；AAB universal APK 在 Pixel 4 启动；没有 FATAL/VerifyError，但上述边界仍需按业务路径抽测。

这说明 molt 的“可验证性”不是宣传语，也说明它当前仍不是“所有运行时路径都已证明安全”的白盒产品。

## 5. 结论与建议

### 按需求选择

| 需求 | 更合适的工具 |
|---|---|
| 运行期对抗专业逆向、Frida/动态调试、重打包、VMP/native/RASP | DexGuard 或国内 L3 加固 |
| Android APK/AAB/AAR/JAR 统一构建期混淆，希望把资源/字符串/assets/控制流和验证一起纳入 | **molt** |
| 只做字符串加密、需要 class 层 AES/ConstantValue | StringFogPro |
| 跨平台应用统一改名/字符串/控制流 | Codename One Hardening（需按其商业/企业方案评估） |
| 只做 APK 资源混淆 | AndResGuard 社区 fork（注意上游维护风险） |
| 新 AAB 资源混淆 | 不建议把 AabResGuard 作为新项目方案（已归档） |
| 研究或历史样本 | Obfuscapk 已归档，不适合生产 |

### 对 molt 的建议

1. **营销**：强调“L2 覆盖 + 工程化 + 可验证”，不要用“比 DexGuard 更强”或“防动态”做标题。
2. **技术优先级**：CFF 全局覆盖率/默认上限（真实工程 500 方法触顶）、动态资源查找与 TypedValue raw 读取、字符串自检残余、全 flavor/业务路径验证；这些比再加一个单维度开关更能缩小与商业产品差距。
3. **仍然不做**：VMP、native 运行时保护、RASP、反调试；这些是产品边界，不是隐藏缺陷。
4. **支持风险**：商业产品有支持合同；molt 是 Apache-2.0 社区项目。若用于商业发布，需在团队内明确维护者和升级责任。

## 6. 仍需核实/未覆盖

- DexGuard 的内部实现细节、AAR/JAR 支持、当前版本号与报价：本次只从官方公开资料核对，不推断。
- AndResGuard 原上游的完整提交时间线：本次确认社区 fork 活跃，原项目状态未单独取得最新一手发布记录。
- StringFogPro 的 JAR 支持范围和测试证据：以官方 README 自述为限，未独立运行其测试。
- Codename One Hardening 的 control-flow 强度、是否覆盖 Android 资源混淆：官方文档只说明其通用 class/string/control-flow 能力。
- 没有任何竞品与 molt 在**同一真实业务工程、同一构建、同一设备**上的横向性能/强度基准；当前比较是能力与公开证据的比较，不是实验室对照。

## 7. 一手来源

- [DexGuard 产品页](https://www.guardsquare.com/dexguard)
- [Discover DexGuard（代码虚拟化/反射/RASP）](https://www.guardsquare.com/discover-dexguard)
- [Guardsquare Android/iOS 更新（app bundles 支持）](https://www.guardsquare.com/blog/guardsquare-announces-updates-to-android-and-ios-mobile-app-security-solutions)
- [DexGuard 8.7 / NDK Add-on 4.0](https://www.guardsquare.com/blog/dexguard-87-and-ndk-addon-40-released)
- [DexGuard 数据表（资源名、资源/asset/字符串/native 加密）](https://www.entrust.cn/sites/default/files/documentation/datasheets/iam-dexguard-ds.pdf)
- [AndResGuard 社区 fork](https://github.com/lalakii/AndResGuard)
- [AabResGuard（归档项目）](https://github.com/bytedance/AabResGuard)
- [Obfuscapk（归档项目）](https://github.com/ClaudiuGeorgiu/Obfuscapk)
- [StringFogPro README](https://github.com/pangu-immortal/stringfogpro/blob/fac890a09d5a47c485e4ef56ad3f85b531353a5f/README_EN.md)
- [Codename One App Hardening](https://www.codenameone.com/developer-guide/app-hardening/)
- [Codename One App Hardening 产品说明](https://beta.codenameone.com/blog/app-hardening-cross-platform/)

内部证据：[ACCEPTANCE.zh-CN.md](ACCEPTANCE.zh-CN.md)、[1.6.0 发布说明](releases/1.6.0.md)。
