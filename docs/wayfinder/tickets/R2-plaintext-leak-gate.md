---
id: R2
title: 明文泄露门禁的检测维度
type: research
status: open
blocked_by: []
blocks: [D3]
---

## Question

如何**证明**字符串加密真的生效、没有明文可读残留，并把它做成构建门禁？

需要确定：
1. 检测对象：DEX 字符串池、`fill-array-data` 常量区、assets、资源表，各自覆盖什么。
2. 判定维度：精确明文匹配（"这条明文还在不在"）vs 字符统计特征（URL/路径/单词/base64 样
   的比例）。后者能发现"加密了但仍可刻画应用行为"的情况。
3. 阈值怎么定：比率阈值？还是只看绝对残留？
4. 失败语义：fail build 还是 warn。误报会导致门禁被关掉（本项目已有先例）。

**参考**：DexCfgObfuscator 的"重扫最终 DEX、选中加密仍可读即 fail"；
`android-security-handbook` 的 `apk-obfuscation-triage.sh` 用字符统计判定是否加密。

**产出要求**：给出检测项清单 + 各自误报风险 + 推荐的失败语义。
