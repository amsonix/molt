---
id: R6
title: R8 9.x 与混淆的交互风险
type: research
status: open
blocked_by: []
blocks: [D3]
---

## Question

AGP 9.0 默认开启 optimized resource shrinking、9.1 默认 `repackageclasses`。这些与 molt 的
资源名混淆、类名混淆如何交互？需要验证哪些组合？

需要确认：
1. `repackageclasses` 与 molt 的 post-R8 类名处理是否冲突（molt 依赖 mapping 做二次处理）。
2. optimized resource shrinking 把资源纳入代码引用图，与"资源名改写"的交互风险。
3. molt 生成的 keep 规则（AAR 通道、CFF、资源）是否阻碍使用方优化；官方 R8 配置分析器
   能否直接用来体检。
4. 官方对库作者的要求（不得宽泛 keep、不得 `-repackageclasses`）与 molt 现状的差距。

**产出要求**：给出需要验证的 AGP×molt 组合矩阵，以及可自动化的体检方式。

## 进展（2026-12-11，本地核实）

已核实的四点：

1. `AarR8Rules` 里的 `-repackageclasses` 写入的是**库构建时的 R8 规则文件**
   （`MoltObfuscateAarPackageTask` 里 `rules.writeText(...)`），**不是** `consumerProguardFiles`。
   官方要求"不得在 consumer 规则里用 `-repackageclasses`"，因此**不违规**。
2. 同一份规则会用 `-applymapping` 复用上次映射——这与 AGP 9.1 默认 `repackageclasses`
   是**两条独立的重打包路径**，需要验证叠加时映射是否仍然自洽。**待验证。**
3. 仓库里没有 `optimizedResourceShrinking` / `shrinkResources` 相关处理。AGP 9.0 起
   optimized resource shrinking 默认开启（资源纳入代码引用图），与资源名改写的交互
   **完全未验证**。
4. `MoltObfuscateAarPackageWiring.kt` 已记录 AGP 9.0 移除 `PostProcessing` DSL 的适配。

**结论**：没有发现已存在的违规；发现两个必须实测的组合（`-applymapping` × 默认
`repackageclasses`、资源名改写 × optimized resource shrinking）。本 ticket 仍 open。
