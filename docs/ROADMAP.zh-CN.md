# Molt Roadmap / Backlog

记录已讨论的方向与状态（含 1.6.0 闭环），按优先级排序。

> 1.7.0 发布说明（候选）：**[releases/1.7.0.md](releases/1.7.0.md)**；1.6.0：**[releases/1.6.0.md](releases/1.6.0.md)**；未完成项与调查见 [RESEARCH §12](RESEARCH.zh-CN.md)。
> 下一个版本规划：**[PLAN-1.7.md](PLAN-1.7.md)**（草案，待确认）。

## 已完成（历史 Backlog 闭环）

| 方向 | 落地 |
|------|------|
| assets 文本加密档（声明清单 + FogAssets 解密 + ContentProvider 初始化） | ✅ 已完成（4 个提交迭代）：调用点改写（`open`/`open(String,int)`）、openFd 常量调用自动排除、AAPT no-compress 媒体扩展名意图层排除、加密条目强制 DEFLATED（openFd 遇压缩必抛 IOException 免疫）、构建期告警经 Gradle logger 输出 |
| DEX nop 扰动（junk nop 注入） | ⚠️ 已实现（`dexPerturb`，seed 派生确定性），但**不改变控制流**——`nop` 不进反编译器 IR，买到的是字节指纹与体积，不是反编译成本。1.6.0 已完成：`dexPerturb` 标记 legacy 并告警，真正的扰动由 `dexControlFlow` 承担；1.7.0 移除实现，只保留 no-op 兼容开关（见 releases/1.6.0.md） |
| Fog/FogAssets 类名随机化（防自动化提取靶子） | ✅ 已完成（1.2.0）：解密类名由 seed 派生（`fogClassName` / `fogAssetsClassName`），每次构建不同；keep 规则按精确 applicationId 前缀生成 |
| 字符串加密迁移到 class 层（post-R8 dex 改写 → R8 前 ASM） | ✅ 已完成（1.5.0）：`MoltObfuscateStringEncryptTask` 挂在 `Scope.ALL` class 产物上，新增解密调用参与 R8 的 dex 拆分计算，从架构上避开 65535 method index 上限；post-R8 字符串加密已关闭 |

## Backlog / 1.6.0 闭环记录（按价值排序）

| 方向 | 服务定位 | 成本 | 状态 |
|------|----------|------|------|
| ~~配置内联化~~（已否决：保护强度不增——解密函数同在 dex 可提取；字符串常量常驻内存 GC 不回收、dex 膨胀。assets 加密按需解密内存可控，保留为唯一方案） | — | — | 已否决 |
| ~~全插件 java.util.logging → Gradle logger 收编~~ | 告警可见性 | 半天 | ✅ 1.4.0 完成（`BuildLog` 显式注入，5 处 JUL 清零） |
| ~~cross-agp 9.3.0 探针行升 gate~~ | 兼容性回归 | 半小时 | ✅ 1.4.0 完成（`feature-probe-cross-agp` 纳入 PR） |
| **资源名混淆的运行时查找安全**（扫描 dex 里 `getIdentifier` 的常量，自动保留对应资源名） | 真实工程兼容性 | 2–3 天（自动推导）/ 半天（预设 + 告警） | **1.6.0 已完成 P0-1**（2026-12-16 真实工程全功能构建/启动通过；21 个动态名称待业务路径抽测），见 releases/1.6.0.md；用于消除 `Resources$NotFoundException: String resource ID #0x0` 这类运行时崩溃 |
| **发布产物敏感信息门禁**（发布前扫 `jar` / `sources.jar`） | 发版安全 | 半天 | **1.6.0 已完成 P0-2**，见 releases/1.6.0.md |
| **CFF 覆盖率修复**（`includeClasses` 缺省取工程包；`maxInstructions` 120→1000；`maxBlocks` 12→100） | 真实工程的控制流覆盖 | 0.5–1 天 | **1.6.0 已完成 P0-3**，见 releases/1.6.0.md |
| **字符串加密强度**（当前 key 随密文一起输出，任意字符串可自解；先把 key 移到 dex 侧，再跨类隐藏，可选 ChaCha20 + 流式扩散） | 安全 | 0.5 + 1–2 + 1–2 天 | **1.6.0 已完成 P0-4**，见 releases/1.6.0.md |
| **下线 `dexPerturb`**（标记废弃；有了 `dexControlFlow` 后它没有独立价值）+ 修正 README/CONFIG 措辞 | 能力描述诚实性 | 1 小时 | **1.6.0 已完成（legacy）**，见 releases/1.6.0.md |
| **`dexControlFlow` 增加 `flatten` 档**（dex 层 CFG 切块 + 状态 dispatch，逐方法回退）——补上与 pre-R8 `cff` 的差距，而不是再造一个扰动器 | dex 层的真实反编译成本 | 1–2 周 | **1.6.0 暂停（shelved）；1.7.0 重启并作为 P0 主轴；D1 安全切片与 D2 覆盖（普通 throw + try/catch + monitor + 保留直接 case 边的 packed/sparse switch（含 switch-only 降级）+ fill-array-data + Android 框架/基础类层次 + 未初始化引用 + 条件化类型族守卫 + 保留前驱类型的后继集合分组 dispatcher 回退）已通过真实工程 full-feature APK 冷启动/首屏和全类 ART 验证（D3M 后 full-feature 安全口径 91,579：共享 45,672 + 分区派发 45,907；D3I/D3F/D3G 历史 83,321/83,249）**，见 [PLAN-1.7](PLAN-1.7.md) / [DEX-FLATTEN](design/DEX-FLATTEN.md) |
| CI 稳定性：`runtime-smoke` 模拟器 + `agp-matrix` 冷缓存耗时 | CI 可靠性 | 1–2 天 | **1.6.0 部分完成；1.7.0 根因已定位（2026-12-17）**：F06/AGP smoke 是 fixture 依赖解析时 Maven Central 返回 429（kotlin-stdlib-jdk8，经 firebase-crashlytics-gradle 传递），不是插件断言失败；probe workflow 已改用 GCS Maven Central 镜像，等待远端 CI 复验，见 RESEARCH §12.3 |
| 额外工程形态（Compose/JNI-heavy/KMP） | 补齐未验证形态 | 约 1 周 | **1.7.0 已由现有真实工程覆盖 Compose 与 JNI-heavy 形态**（Compose BOM、192 个 `@Composable`/`setContent` 源文件、Compose Categories 页面、全类 ART verify；每 ABI 25 个 `.so`、527 个 native 方法、native 库未变）；KMP 未单独覆盖，见 RESEARCH §12.4 |
| L2 控制流替换的完整形态（`2addr` 算术拆分） | 控制流混淆覆盖 | 1 周 | 未排期：需要活跃变量分析找临时寄存器；1.4.0 只做不需要额外寄存器的等价替换，避免寄存器分配风险 |





## 低优先（记录在案）

- **PNG 无损压缩**（`imagePngLosslessCompress`，纯 Java：filter 重选 + Deflater level 9）
  - 定位：**纯体积优化**，与差异化/抗指纹正交（无损不改变像素 hash；确定性压缩下同源图字节 hash 包间仍一致，不构成差异化手段）
  - 收益：图片体积 -5~15%；对整体 APK 影响有限（图片通常非大头）
  - 依赖：无（构建期纯 Java）；执行顺序需在 anti-detect metadata 注入**之前**
  - 不做 JPEG 无损（收益 <5%，需 native 工具链，现有有损微压缩已覆盖）

## 明确不做的方向

- 代码虚拟化（数人年工作量，商业护城河，非自研范围）
- so 加密 + 运行时解密加载（第三方 SDK 的 so 解密流程不受控，Play 审查风险）
- 透明 AssetManager hook（ArtMethod 替换——AOSP 实证：entry_point 偏移在 7.0 / 8.0-11 / 12+ 三个时代为 44 / 28 / 24 三套，且 12+ ART Mainline 化使设备实际 ART 版本不可预测；政策灰色 + native crash 不可恢复，属商业产品预算）
- 7z 二次压缩（Play 禁用 LZMA 增量更新，且是强指纹特征）
- PNG/JPEG 有损微压缩之外的重度图片变换（由 WebP/资源收紧等构建配置承担）

## 竞品定位

| 竞品 | 生态状态 | 对 molt 的意义 |
|---|---|---|
| R8 | 活跃，AGP 内置 | **叠加对象**，不是对手 |
| DexGuard | 活跃商业产品 | 有 VMP / code virtualization / native / RASP / 资源加密；支持 app bundles；商业授权，无公开报价 |
| AndResGuard | 上游较旧，社区 fork 2.0.4 活跃 | APK-only；AAB 强制后对 Play 上架失效 |
| AabResGuard | 官方已归档（2025-04-08） | AAB-only；不再维护 |
| Obfuscapk | 2024-07 归档 | 研究型，无威胁 |
| StringFogPro | 活跃（2026-11） | class 层字符串加密；资源/CFF 不在定位内 |
| 国产加固（梆梆/爱加密/360/乐固） | 活跃，第四代 VMP | 运行时加固，不同赛道 |

**定位**：构建期、免费、可验证。**唯一确定领先的维度**：可验证性（单测 / 产物断言 / 真机断言 / 跨版本矩阵 / 变异检验，竞品基本是黑盒）。**明确不追**：VMP、native so 保护、RASP（见上节）。

## 新功能准入条件

任何新能力进入版本前必须满足：

| # | 条件 | 说明 |
|---|---|---|
| 1 | **反向断言** | 关掉功能后产物必须回到基线（字节级或指标级）；做不到就不算功能，只是"看起来更乱" |
| 2 | **真机三段** | 接入 `runtime-acceptance.sh`（反射 / SPI / 组件 / provider） |
| 3 | **性能不退化** | 用 `am start -W` 中位数测量，退化阈值写进验收标准 |
| 4 | **文档同步** | `docs/CONFIG`、`docs/ACCEPTANCE`、`CHANGELOG` 三处同时更新 |
| 5 | **CI 覆盖** | 能挂 `release-gate` 就挂；只有真机项允许留在人工 |

**第 1 条是硬门槛。** 1.3.0 的教训：`dexPerturb` 有单测、有开关，但没人能回答"它到底让逆向变难了多少"——因为没有可证伪的指标。

## 完整度的边界

- 保护覆盖面在**已知形态上完整**；差的 5% 是明确不做的方向（VMP / native / RASP）。
- **Compose 与 JNI-heavy 形态**已由现有真实工程验证（full-feature 构建、全类 ART verify、Compose Categories 页面、每 ABI 25 个 native 库、527 个 native 方法）；**动态特性、KMP** 形态仍未验证。
- 1.3.0 的事实：sample 跑几个月全绿，接第一个真实工程一天内暴露 3 个问题（AGP 9 配置失败、AAR `VerifyError`、package-private 跨包）。所以"sample 全绿"不等于"工程可用"。
