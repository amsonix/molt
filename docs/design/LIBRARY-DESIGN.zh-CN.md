# Library / SDK 整包模式 · 设计说明

> 回答"**为什么这么设计**"。使用说明见 [../LIBRARY.zh-CN.md](../LIBRARY.zh-CN.md)，能力对照见 [../CHANNEL-MATRIX.zh-CN.md](../CHANNEL-MATRIX.zh-CN.md)。
> 关联 issue：<https://github.com/amsonix/molt/issues/2>

---

## 1. 问题

### 1.1 混淆改变的是可见性边界，不是名字

一个符号被混淆之后有两个性质：**不再对包外可见**、**不再保证跨版本稳定**。

所以受保护的产物必然是两层：外层是承诺稳定的公开面，内层是可变、不可见的实现。混淆之所以有效，正是因为边界内的一切不再构成承诺。

这条边界在 app 上是天然的——app 是终点，外面没有代码。**在 AAR 上没有**：AAR 之外还有宿主，宿主可能按名引用你的 manifest 组件、layout 里的自定义 View、公开 API。

> AAR 的可见性边界不能靠猜，只能靠声明。

### 1.2 落到具体障碍

最初的尝试是"每个 library 各自改名自己的 AAR"，直接撞在一个事实上：

> AAR 的 `res/**/*.xml` 保存的是符号名（`@color/foo`），它的有效性要到消费方执行 `aapt2 link` 时才被检验。

逐模块改名必然悬空，样例上可直接复现：

```
error: resource color/color_2E79B8 not found
error: resource drawable/library_drawable not found
```

**根因**：改名决策必须发生在"能看见全图"的地方，而 AAR 不是那个地方。

---

## 2. 决策一览

| # | 决策 | 为什么 | 排除了什么 |
|---|---|---|---|
| 1 | **合并成一个包**（`mode = merge`） | 把边界画大，让跨模块引用落在边界内，改名才自洽 | 逐模块改名（悬空）、单模块 transform |
| 2 | **R8 用 AGP 内嵌的那份** | 零下载、零子进程、版本天然对齐 | 引 21MB `com.android.tools:r8` + `javaexec` |
| 3 | **组件/View 的名字取自 R8 的 mapping** | 与普通类同一套命名，不再出现两套 | 自己按 seed 派生名字 |
| 4 | **公开面走标准通道** | 三种作用分别由 proguard / consumer-rules / excludePatterns 表达 | 自造 `publicApiPackages` 跨三处 |
| 5 | **资源名带 namespace 指纹** | 跨包撞名从概率问题变成结构问题 | 只靠加长名字降概率 |
| 6 | **consumer rules 进整包 R8** | 反射入口在整包这一遍就保住 | 只读工程自己的 proguard 文件 |

下面逐条展开。

---

## 3. 决策 1：合并成一个包

```
单模块 AAR 改名（放弃）        整包合并后改名（采用）
  A.aar  B.aar                  A.aar + B.aar
   各自改名 → 引用悬空             └─ 合并 → 改名 → 自洽
```

业界同类方案（DexGuard 8.7 的 fat AAR 支持）走的正是这条路。

**非目标**：不替代 app 侧的 `resources.arsc` 混淆（可叠加）；不内联外部 Maven AAR（保持 POM 依赖）；不占用 `build/outputs/aar/`。

### 3.1 为什么依赖闭包必须用运行时类路径

```
variant.runtimeConfiguration.incoming.resolutionResult.allComponents
  -> 过滤 ProjectComponentIdentifier，排除自己与 excludeDeps
```

**不能用 `compileConfiguration`**：上游用 `implementation project(":x")` 声明的依赖不会出现在下游的编译类路径上，只出现在运行时类路径上。

样例实测（`library -> resources -> core -> base`，其中 `resources` 用 `implementation` 依赖 `core`）：

| 配置 | 闭包 |
|---|---|
| `compileConfiguration` | `[:library, :resources]` ← 漏掉 core 与 base |
| `runtimeConfiguration` | `[:base, :core, :library, :resources]` ← 完整 |

用错的话产物里没有 core/base 的类和资源，消费方运行到就 `NoClassDefFoundError`。

---

## 4. 决策 2：R8 用 AGP 内嵌的那份

最初打算引 `com.android.tools:r8`（21MB）+ `javaexec` 跑。后来发现 **AGP 的 `builder` jar 里就带着完整 R8**：

| AGP | 内嵌 R8 |
|---|---|
| 8.0.2 | 8.0.46 |
| 8.5.1 | 8.5.27 |
| 8.13.2 | 8.13.19 |
| 9.3.1 | 9.3.16 |

于是改成：插件 `compileOnly(AGP)`，运行时直接调 `R8.run(R8Command)`。所需 API（`R8Command.Builder`、`BaseCompilerCommand.Builder.setMode`、`OutputMode.ClassFile`）在四个版本上都存在。

**代价**：行为随 AGP 版本变化，同一份 keep 规则在不同 AGP 上产出可能不同。

---

## 5. 决策 3：组件/View 的名字取自 R8 的 mapping

早期组件和 View 的新名字由 molt 按 seed 派生（`__molt.cq8.a0.t1`），而普通类是 R8 改的（`__molt.a`）——同一份产物里两套命名。

现在的链路：

```
1. R8 规则对被改名的类别输出 -keep,allowobfuscation class X { <init>(...); }
   （保住不被 shrink，但允许改名；未开启改名的类别保持严格 -keep）
2. aapt2 的 --proguard 会给 View 生成严格 -keep，会挡住改名
   → 决定让 R8 改名 View 时，把这几行同步放宽
3. 改名阶段读 r8-mapping.txt（只取类行，跳过成员行与注释）
4. 名字从 mapping 取；被 keep 住的不纳入
```

样例实测：

```
LibraryActivity -> com.example.shell.lib.__molt.a
LibraryView     -> com.example.shell.lib.__molt.b
manifest: <activity android:name="com.example.shell.lib.__molt.a" ...>
layout:   <com.example.shell.lib.__molt.b
```

`minifyEnabled = false` 时回落到 seed 派生，所以组件改名可以独立于 R8 开启。

### 5.1 代价与补偿

名字由 R8 全图分配，代码增删可能重排 → 产物不可复现。补偿是 `mappingFile`：把上一版的 `r8-mapping.txt` 通过 `-applymapping` 传进去。

> 诚实说明：在 sample 规模下，即便不用 `mappingFile`，R8 对相同输入的分配本来就是确定的，没能构造出真实的"名字漂移"对照。这条属于保险机制。

---

## 6. 决策 4：公开面走标准通道

一度有过 `publicApiPackages`，一处声明驱动三件事：整包 R8 的 `-keep public`、阻止组件/View 改名、写进 AAR 的 `proguard.txt`。

后来删了，三条理由：

1. **三者都能由标准通道表达**：`proguard-rules.pro`、`excludePatterns`、`consumer-rules.pro`
2. **"唯一能保护消费方"这个说法是错的**：实测入口模块与被合并模块的 `consumer-rules.pro` 都会经合并进 AAR 的 `proguard.txt`
3. 留着它等于在插件里再定义一套"公开面"概念

代价是用户要在两个 proguard 文件里各写一次。为了不让"漏写 consumer-rules"静默坏在消费方，补了一条构建期检查：把工程 proguard 规则里的 `-keep class` 与 AAR 的 `proguard.txt` 比对，未覆盖的逐条告警。

同一轮删掉的还有 `keepResources`——它与 `keep.xml` 是同一件事，只多一个"不用建文件"的便利。

---

## 7. 决策 5：资源名带 namespace 指纹

资源名在宿主里是 `type/name` 平铺，没法像类名那样用 `<namespace>.__molt` 包隔离。两个独立混淆的 SDK 抽到同一个短名时，宿主合并资源会冲突。

先把名字加长到 3–5 字母（撞名概率 1.7% → 0.05%），但那还是概率。

现在改成**指纹分区**：生成的短名以 namespace 派生的两字母开头。

```
com.example.shell.lib  -> xm  ->  res/layout/xmchd8.xml
com.example.other.sdk  -> ms
com.acme.sdk           -> mg
```

不同 namespace 的指纹不同，名字第一位就分开，**不可能撞**。残余概率只剩"两包撞同一指纹（1/676）且随机部分也相同（0.05%）"≈ 7e-7。

代价：名字多两个字符；同包资源共享前缀（能看出"属于同一包"，看不出用途）。

---

## 8. 决策 6：consumer rules 进整包 R8

整包自己在跑 R8，如果不读被合并模块的 `consumer-rules.pro`，那些"消费方不能删"的规则在整包这一遍就失效——反射入口会被 shrink 掉。

所以规则顺序是：

```
-applymapping <mappingFile>
生成规则（manifest 组件 / XML View / junk / fog / repackageclasses）
工程 proguard 文件（proguardFiles 或反射读 buildTypes）
合并包里各模块的 consumer rules
aapt2 --proguard
```

---

## 9. 实现要点：合并算法

输入是**未经 molt 变换的 raw AAR**（`bundle<Variant>Aar` 的输出）。

### 9.1 命名空间归一

合并后 manifest 的 `package` = 入口模块的 namespace。依赖模块对自身 `R` 的引用要重映射：

```
com/example/res/R       -> com/example/lib/R
com/example/res/R$color -> com/example/lib/R$color
```

只对**恰好等于 `<depNs>/R` 或以 `<depNs>/R$` 开头**的 owner 生效，字段名与描述符不动。不重映射 `BuildConfig`（它是真实类，合并后仍在原包名下）。

AAR 的 `classes.jar` 里本来就没有 `R.class`（AGP 会剥离），所以重映射的是**引用**，不搬定义。

### 9.2 资源合并

- **文件资源**（`res/<type>/<name>.<ext>`）：同名即冲突
- **values 资源**：按 `<type>/<name>` **name 粒度**归并，不是按文件覆盖

冲突策略 `conflictPolicy`：`fail`（默认）或 `firstWins`。**不允许改名消解冲突**——那会改变对外契约。

### 9.3 R.txt

逐行 `type name` 去重并集。`int[] styleable Foo { ... }` 与 `int styleable Foo_attr N` 必须**同进同出**，索引不连续则 `fail`。

### 9.4 Manifest

`uses-sdk` 取 max；`uses-permission` / `uses-feature` / `queries` 按名字去重；组件按 FQCN 去重、入口优先；**`android:authorities` 冲突必须 fail**（进程级唯一标识，静默覆盖会运行时崩溃）。

### 9.5 其它条目

`assets` 合并；`libs/*.jar` 并进 `classes.jar`；`jni/<abi>` 按 abi 合并；`proguard.txt` 拼接去重；`aar-metadata.properties` 取 max；`annotations.zip` / `lint.jar` / `public.txt` 丢弃；`META-INF/molt/**` 永不产生也不搬运。

---

## 10. 实测读数

| 结论 | 读数 |
|---|---|
| 运行时闭包 vs 编译闭包 | `[:library,:resources]` vs `[:base,:core,:library,:resources]` |
| 逐模块改名必破 | `color/color_2E79B8 not found` |
| AGP 内嵌 R8 可用 | 8.0.2→8.0.46 / 8.5.1→8.5.27 / 8.13.2→8.13.19 / 9.3.1→9.3.16 |
| `getProguardFiles` 反射 | 4.2.0 / 7.4.2 / 8.0.2 / 8.5.1 / 8.13.2 / 9.3.1 有；**3.6.4 没有** |
| 组件改名走 R8 mapping | `LibraryActivity -> __molt.a`，manifest 与 layout 同步 |
| `mappingFile` 生效 | 手写 `-> __molt.zzz` 后被采纳 |
| 资源指纹分区 | `com.example.shell.lib -> xm`，产物 `res/layout/xmchd8.xml` |
| consumer rules 合并 | 入口与被合并模块的规则都进了 AAR 的 `proguard.txt` |
| `single` 模式的引用缺口 | 发布出的 AAR 无 `lib_name`，宿主链接报 `resource ... not found` |

---

## 11. 边界与取舍

| 限制 | 性质 |
|---|---|
| 没有 `resources.arsc` | 结构：AAR 的资源表由消费方 link 合成，只能做名字级混淆 |
| 外部依赖不在整包 R8 视野 | 有意：那些类由消费方的 R8 处理，`-dontwarn` 掩盖缺类 |
| `single` 无法归因外部依赖的资源 | 命中未合并工程依赖的引用会 fail；但既不在包里也不在依赖里的，可能是外部 Maven 资源也可能是拼写错误，只能告警 |
| 工程依赖不进 POM | project 依赖没有 Maven 坐标，所以有工程依赖时只能用 `merge` |
| 坐标去重做不到 | 结构：整包把多个坐标合成一个 |
| 指纹只有两个字母 | 撞同一指纹概率 1/676，叠加后约 7e-7 |
| R8 行为随 AGP 版本变 | 用内嵌 R8 的必然结果，换取零依赖与版本对齐 |
