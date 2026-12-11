---
id: R2
title: 明文泄露门禁的检测维度
type: research
status: closed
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

## Resolution

**能被 fail 的判定只有一个：以"变换自己的选择集"为基准，在最终 APK/AAB 的所有 `classes*.dex`
上做整值精确匹配，命中数阈值 = 0。**

分项结论：

1. **全池匹配必须只做诊断**。DEX 字符串池同时装着类型描述符、成员名、source_file、debug
   参数名、注解名与值、static 初值、call-site 名，按"池里是否有这个值"判定必然误报。
   `DexCfgObfuscator` 也正是这么分的（运行时载荷命中才 fail，全池同值仅诊断）。
2. **字符统计不能做门禁**（本条否掉了上一轮调研里的建议）。两个原因叠在一起：
   - molt 的 `shouldEncrypt` 明确跳过含 `/` 的字符串（URL/路径）与纯标识符，所以 triage 的
     "URL 数 = 0"天然不成立；
   - molt 密文是非可打印 UTF-16，triage 的 `[\x20-\x7e]{5,}` 窗口**根本采不到密文**，
     只会采到故意留下的明文，于是结论恒为"未加密"。
   结论：字符统计只能做取证分诊，不能当门禁指标。
3. **日志计数不是证据**：`encrypted=N` 只说明改动数；而且该 task 有 `@OutputFile`，
   UP-TO-DATE 时日志根本不打印。
4. **失败语义分层**：
   - fail：site-scoped 精确命中、覆盖不全、证据缺失/解析失败（fail closed）
   - warn/report：全池匹配、`resources.arsc` 与未命中清单的 assets、统计指标
   - 逃生阀 `gate=fail|warn|off` 必须显式；warn 时报告写 `PASS_WITH_WARNINGS`，发布脚本检查该字段
5. **阈值**：泄漏 = 0；覆盖 = 下限（`encrypted >= 1`、coverage=FULL、visited>0）；白名单必须
   复用变换的同一决策函数（`keepStrings`/`excludePackages`/`minLength`），不许第二份手写清单。
6. **增量**：不要依赖 UP-TO-DATE。gate task 每次跑，缓存 key = SHA256(排序后的各 dex 哈希 +
   配置摘要 + 工具/gate 版本)，命中则复用报告并打印 reused；证据缺失/损坏/不匹配一律 fail closed。
   **不要用整包 APK 字节做 key**（签名与对齐会变）。
7. **两个必须先处理的前置缺口**（已本地核实，见 D4 与"声明的范围"）：
   - `ClassTransformVisitors` 只有 `visitMethod`/`visitCode`/`visitLdcInsn`，**没有 `visitField`**，
     所以 `static final String` 的 ConstantValue 仍以明文留在 `static_values`。门禁一上线就会红。
   - `shouldEncrypt` 跳过含 `/` 的字符串（`StringEncryption.kt:237`），所以报告**不得**声称
     "端点不可读"，必须写明 claim 的 scope。

**验收**：构造一个含 `static final String` 与 URL 的夹具，门禁必须分别报出"已知未覆盖"与
"策略不加密"，且对真正漏掉的 LDC 明文 fail。
