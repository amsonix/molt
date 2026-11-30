# Library / SDK 独立交付

> English: [LIBRARY.md](LIBRARY.md)

把一个 Android library 模块打包成**受保护的、可独立发布的 AAR**。

---

## 1. 核心概念：包可见性与包隔离

理解 `aarPackage` 之前先要理解一件事：**混淆改变的不是"名字"，而是可见性边界。**

### 1.1 混淆 = 把符号移出外部契约

一个符号（类名、资源名、assets 路径）被混淆之后，它：

- **不再对包外可见**——外部按原名字找不到它
- **不再保证跨版本稳定**——每次构建可能分配成不同的名字

所以受保护的产物天然是两层：

```
┌─────────────────────────────────────────┐
│  公开面（边界外）                        │
│  名字固定、跨版本稳定、外部可引用         │
│  Activity / Service / 公开 API / keep 资源│
├─────────────────────────────────────────┤
│  内部实现（边界内）                      │
│  名字被改、外部不可见、跨版本可能变        │
│  内部类 / 内部资源 / assets / 常量        │
└─────────────────────────────────────────┘
```

> **混淆之所以有效，是因为边界内的一切不再构成对外承诺。**

边界没有被画清楚的话，外部依赖了某个被改名的东西，就在运行时断掉。

### 1.2 app 有天然边界，AAR 没有

| | 边界来自哪里 | 需要声明吗 |
|---|---|---|
| **app** | 应用本身就是终点，外面没有代码 | ❌ 不需要 |
| **library / AAR** | **没有**——AAR 之外还有宿主 | ✅ 必须显式声明 |

AAR 是半成品：它被别的工程消费时才被 link 进最终产物。宿主可能按名引用你的**任何**东西——

- manifest 里 `android:name="com.example.sdk.PublicActivity"`
- layout 里 `<com.example.sdk.PublicView>`
- 代码里按全限定名实例化的自定义控件

这些名字一旦被改，宿主就找不到了。**AAR 的可见性边界不能靠猜，只能靠声明。**

### 1.3 `aarPackage` 做的就是"把这条边界造出来"

| 机制 | 在边界上的作用 |
|---|---|
| **合并成一个包**（`mode = merge`） | 把边界画大：包内跨模块引用都落在边界内，改名才能自洽 |
| **公开面声明**（proguard / consumer-rules / excludePatterns） | 明确"边界外允许引用什么" |
| **组件 / View 不改名** | 它们在边界外（宿主按名引用） |
| **资源名混淆 + namespace 指纹** | 边界内的资源名不可见，且两个 SDK 不会互撞 |
| **consumer rules 进 AAR** | 让消费方的 R8 也尊重这条边界 |
| **keep 校验 / 引用闭合检查** | 验证边界没有漏洞 |
| **mapping 随产物发布** | 名字变了，但你还能还原崩溃栈 |

没有 `aarPackage` 时，你只能在"完全不保护"和"保护了但宿主会崩"之间二选一——缺的正是这条边界。

### 1.4 两条推论

**推论一：边界外的名字不能改。**
Activity / Service / Provider / Receiver、XML 里出现的自定义 View、公开 API 类、`keep.xml` 里的资源——都必须显式保住。漏一个就崩在消费方，而**你这边构建是绿的**。

**推论二：边界内的一切都可能变。**
内部类名、内部资源名、assets 路径、字符串常量，混淆后就当作"每次构建都会变"。跨版本依赖它们（比如硬编码资源名去 `getIdentifier`）会在某次升级后静默失效。

---

## 2. 我该用吗

### 2.1 一句话判断

| 情况 | `mode` |
|---|---|
| 只是 app 的依赖，由 app 打包 | `off`（默认） |
| 发布 AAR，子模块可见性你自己保证 | `single` |
| 发布 AAR，让 molt 连子模块一起合并 | `merge` |

`single` 只改本模块，子模块怎么进宿主由你负责——做不到就用 `merge`（见 2.3）。

### 2.2 三种模式的能力对比

同一个 `aarPackage` 块，`mode` 决定它在哪些环节真正生效：

| | `off`（默认） | `single` | `merge` |
|---|:---:|:---:|:---:|
| **编译期能力**（Junk / 资源 overlay / keep.xml / Fog） | ✅ | ✅ | ✅ |
| **产物改写**（类名、资源名、字符串、扰动、assets） | ❌ 不碰产物 | ✅ 只改本模块 | ✅ 全包一致 |
| **资源名混淆** | ❌ | ✅ 只覆盖自己 | ✅ 覆盖合并后的整包 |
| **组件 / View 改名** | ❌（设了告警） | ✅ | ✅ |
| **整包 R8**（`minifyEnabled`） | ❌ 任务不注册 | ✅ 只看得到本模块 | ✅ 看得到全图 |
| **引用闭合检查**（`verifyResources`） | ❌ | ⚠️ 跨模块引用 **fail**，无法归因的只 warn | ✅ 找不到就 **fail** |
| **keep 验包**（`verifyAarKeep`） | ❌ | ✅ | ✅ |
| **工程内依赖的处理** | — | ❌ **既不进包，也不进 POM** | ✅ 合并进包 |
| **产出受保护的 AAR** | ❌ 用 AGP 原始 AAR | ✅ `build/molt-aar/<variant>/` | ✅ 同左 |
| **mapping 输出 / 发布任务** | ❌ | ✅ | ✅ |

把表读成三句话：

- **`off`** 只借用编译期能力（往工程里注入 Junk、overlay、Fog 源码），**产物一个字节都不改**。设了产物级开关会告警。
- **`single`** 产出受保护的 AAR，但**只改写本模块**：子模块的类与资源既不进包也不进 POM，所以"跨模块可见性一致"这件事要你自己保证。
- **`merge`** 先把运行时闭包里的工程依赖合成一个包，**在"看得见全图"的位置**做混淆——跨模块引用天然自洽，不需要你额外做什么。

### 2.3 `single` 把可见性一致的责任交给了你

选 `single` 时 molt 只处理本模块。如果你的代码或资源引用了子模块，宿主那一侧就会缺东西：

| 你引用了什么 | 宿主侧的表现 | 时机 |
|---|---|---|
| 子模块的**资源**（`@string/sub_name`） | `resource string/sub_name not found` | **编译期**（link 失败） |
| 子模块的**类**（`com.sub.Foo`） | `NoClassDefFoundError` | **运行时** |

实测（`mode = single` 发布出的 AAR，其 `R.txt` 里没有子模块的 `lib_name`；宿主按原名引用）：

```
error: resource string/lib_name (aka com.host.app:string/lib_name) not found
error: failed linking references.
```

同一个宿主换成 `merge` 产物就正常——因为 `lib_name` 已经在包里了。

所以用 `single` 之前，必须能对下面任意一条给出肯定回答：

1. **本模块不引用任何子模块的符号**——纯独立模块，这是最干净的情况
2. **子模块已单独发布，且宿主会显式引入**——POM 表达不了 project 依赖，所以这一步得你自己（或 SDK 文档）保证
3. **你在宿主侧补齐了这些依赖**——手动声明、或把子模块也打进另一个 AAR

三条都不成立就用 `merge`。

> 换句话说：`single` 不是"简化版 merge"，而是**把跨模块可见性的责任从工具转移给你**。molt 在构建期会告警列出"你依赖了哪些工程模块却没打包进去"，但那只是提醒——是否安全，取决上面三条。

### 2.4 构建期会直接拦下的跨模块引用

`single` 模式虽然不合并依赖，但 molt 会读**未合并的那些工程依赖 AAR**，拿到它们的资源名与类名。所以：

- 引用命中了未合并依赖的资源 / 类 → **确定断裂，构建失败**，并指名道姓：

  ```
  res/layout/library_overlay.xml 引用了未合并的工程依赖资源 color/color_fd3a69
  （mode=single 不会打包它，请改成 merge 或把该模块单独发布）
  ```

- 既不在包里、也不在任何未合并依赖里 → 可能是外部 Maven 依赖的资源，也可能是拼写错误，
  构建期分不出来 → **只告警**，列进 `link-check.txt`

也就是说 `single` 不是"只能提示"：**该断的照样断**，只有真正无法归因的才降级成提示。


---

## 3. 快速开始

```groovy
// library/build.gradle
plugins {
    id 'com.android.library'
    id 'io.github.amsonix.molt'
}

group = 'com.example.sdk'          // 发布坐标（不写则回落 namespace）
version = '1.2.0'                  // 必填，发布时校验

android {
    namespace 'com.example.sdk'
    defaultConfig {
        consumerProguardFiles 'consumer-rules.pro'   // 见第 5 节
    }
    buildTypes {
        release {
            minifyEnabled false                       // 必须关，见 4.1
            proguardFiles 'proguard-rules.pro'        // molt 会自动读
        }
    }
}

molt {
    componentRename.enabled.set(true)
    componentRename.excludePatterns.set(['com.example.sdk.PublicActivity'])
    viewRename.enabled.set(true)
    viewRename.excludePatterns.set(['com.example.sdk.PublicView'])

    aarPackage {
        mode.set('merge')
        minifyEnabled.set(true)
    }
}
```

构建与发布：

```bash
./gradlew :library:moltAarPackageRelease                      # 产出 AAR
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal   # 发布
```

---

## 4. 八个选项

| 选项 | 默认 | 说明 |
|---|---|---|
| `mode` | `"off"` | `off` 不启用；`single` 只处理自己；`merge` 合并工程依赖 |
| `excludeDeps` | `[]` | 不合并的工程模块，如 `[":shared"]`（已单独发布） |
| `artifactId` | `project.name` | 产物 artifactId；groupId / version 用 Gradle 的 `group` / `version` |
| `proguardFiles` | `[]` | 给整包 R8 的规则文件；不写则自动读 `buildTypes.*.proguardFiles` |
| `mappingFile` | 未设置 | 上一版 `r8-mapping.txt`，走 `-applymapping` 钉住已分配的名字 |
| `conflictPolicy` | `"fail"` | 合并冲突策略：`fail` / `firstWins` |
| `minifyEnabled` | `false` | 在合并后的类图上跑 AGP 内嵌的 R8（shrink + 类名混淆） |
| `verifyResources` | `true` | 用 aapt2 link 校验资源引用并生成 keep 规则 |

### 4.1 `minifyEnabled` 与 AGP 的 `minifyEnabled`

同名，作用对象不同：

| | 谁跑 R8 | 输入 |
|---|---|---|
| `android.buildTypes.release.minifyEnabled` | AGP | 单个模块 |
| `aarPackage.minifyEnabled` | molt | **合并后的全图** |

**不能同时开**：AGP 先跑一遍单模块 R8 会把类删掉，molt 再合并就缺东西。构建期会拦。

### 4.2 `mappingFile` 什么时候用

R8 的名字由全图分配，代码增删可能让它重新分配。要保证**已发布的名字不变**（消费方的符号表、崩溃日志还能对上），把上一版产物里的 `r8-mapping.txt` 传进来：

```groovy
aarPackage {
    mappingFile.set(file('publish/1.1.0-r8-mapping.txt'))
}
```

mapping 里已有的类沿用旧名，新增类由 R8 正常分配。

---

## 5. 公开面：如何把东西暴露给外部

**公开面 = 你承诺外部可以引用的东西。** 没有声明的，molt 一律当作内部实现去改。

这是最容易出错的地方，**没有单个 DSL 选项可以一次搞定**——因为公开面分散在四种机制里，各自负责不同的失败点。

### 5.1 我想公开 X，该做什么

按你要暴露的东西查这张表：

| 我想让别人能用 | 要写的地方 | 漏了会怎样 |
|---|---|---|
| **一个普通类**（`SdkClient`、`Config`、接口、回调） | ① `proguard-rules.pro`<br>② `consumer-rules.pro` | 消费方 R8 把类删掉或改名 → **运行时** `NoClassDefFoundError` |
| **一个 Activity / Service / Provider / Receiver**（宿主在 manifest 写全限定名） | ①②同上<br>③ `componentRename.excludePatterns` | 宿主找不到组件 → **运行时** `ClassNotFoundException`，或 Activity 起不来 |
| **一个自定义 View**（宿主在 layout 里写全限定名） | ①②同上<br>③ `viewRename.excludePatterns` | 宿主 inflate 失败 → **运行时** `InflateException` |
| **一个资源**（宿主在 XML / 代码里按原名引用） | `keep.xml` | 宿主**编译期**报 `resource string/foo not found` |
| **反射入口**（`Class.forName`、`ServiceLoader`） | ① `-keep`（+ `-keepnames`）<br>② consumer 里同样 | 反射拿不到 → **运行时** `ClassNotFoundException` |
| **Parcelable / Serializable** | `-keep class * implements android.os.Parcelable { *; }`<br>（jar 里放同一份） | 反序列化时字段被改 → **运行时**崩 |

> 普通类和组件/View 都要写"两遍 proguard + 一处 excludePatterns"——**两遍 proguard 保护的是两个不同的 R8**，见 5.2。

### 5.2 为什么一个类要写两遍

因为整个链路上有**两个 R8**：

| 谁跑 | 什么时候 | 读哪份规则 |
|---|---|---|
| **你的**整包 R8（`minifyEnabled`） | 构建 AAR 时 | `proguard-rules.pro` |
| **消费方**的 R8 | 他打包 app 时 | AAR 里的 `proguard.txt` ← 由你的 `consumer-rules.pro` 生成 |

```
proguard-rules.pro  ──► 保护 AAR 生成时      ──► 类还在、名字不变
consumer-rules.pro  ──► 塞进 AAR 的 proguard.txt ──► 消费方 R8 也不动它
```

只写第一个：AAR 里类名是对的，但消费方的 R8 看到"没人用这个类"就把你删了。

**而且**：`consumer-rules.pro` 里的规则默认是空的——AGP 不会自动从 `proguard-rules.pro` 复制一份。

### 5.3 四种机制的具体写法

#### `proguard-rules.pro`（保护你自己的 R8）

```proguard
-keep class com.example.sdk.api.** { public protected *; }
-keep class com.example.sdk.ReflectiveEntry { *; }
```

#### `consumer-rules.pro`（保护消费方的 R8）

```proguard
-keep class com.example.sdk.api.** { public protected *; }
```

还要在 `buildTypes` 里声明，AGP 才会把它写进 AAR 的 `proguard.txt`：

```groovy
defaultConfig {
    consumerProguardFiles 'consumer-rules.pro'
}
```

molt 会在构建期比对：工程 proguard 规则里的 `-keep class` 若在 AAR 的 `proguard.txt` 里没有覆盖，逐条告警。

#### `excludePatterns`（保护 molt 的改名阶段）

```groovy
molt {
    componentRename.excludePatterns.set(['com.example.sdk.PublicActivity'])
    viewRename.excludePatterns.set(['com.example.sdk.PublicView'])
}
```

支持通配：`com.example.sdk.*`、`*Hilt_*`。

这一层和 proguard **互不替代**：proguard 规则在 R8 阶段生效，而组件/View 的改名发生在 R8 之后的 ASM 阶段，读的是 `excludePatterns`。

#### `keep.xml`（保住资源原名）

`res/raw/keep.xml`，或任意含 `tools:keep` 的 `res/raw` XML：

```xml
<resources xmlns:tools="http://schemas.android.com/tools"
    tools:keep="@string/api_key,@drawable/sdk_logo" />
```

资源不需要写在 consumer rules 里：名字一旦保住，消费方看到的 `R.txt` 就是原名。

实测（宿主按原名引用一个被改名的资源）：

```
error: resource string/lib_name (aka com.host.app:string/lib_name) not found
error: failed linking references.
```

把 `@string/lib_name` 加进 `keep.xml` 后，同一个宿主工程构建通过。

### 5.4 失败时机：为什么一个都不能漏

| 你漏了什么 | 谁会发现 | 什么时候 |
|---|---|---|
| `consumer-rules.pro` | 消费方 | **运行时**（他的构建是绿的） |
| `excludePatterns`（组件/View） | 宿主 | **运行时**（他的构建多半也是绿的） |
| `keep.xml`（资源） | 宿主 | **编译期**（宿主链接时报找不到） |
| `proguard-rules.pro` | 宿主（若代码里直接引用）/ 消费方 | **编译期**找不到类；反射路径则是**运行时** |

**大部分失败都发生在宿主侧，而且你这边构建是绿的。** 资源是唯一在编译期就响的；其余三类要等到运行时——所以第 7 节专门按症状列了一遍。

### 5.5 最小公开面清单

一个典型 SDK 接入时，按顺序过一遍：

```
1. 把对外 API 的包写进 proguard-rules.pro
2. 复制同一份到 consumer-rules.pro，并在 defaultConfig 里声明
3. 所有 manifest 组件、layout 里出现的自定义 View → excludePatterns
4. 宿主会按原名引用的资源 → keep.xml
5. 跑一次构建，确认没有 consumer-rules 覆盖告警
6. 把 AAR 给一个真实宿主工程接一次，装到设备上点一遍
```

第 6 步不能省：前五步都只保证"声明没漏"，不保证"运行时真的没断"。

---

## 6. 构建、产物与发布

### 6.1 任务与产物

```bash
./gradlew :library:moltAarPackageRelease
```

产物目录 `build/molt-aar/<variant>/`：

```
<artifactId>-<version>.aar            受保护的 AAR
<artifactId>-<version>.pom            坐标 + 外部依赖
r8-mapping.txt                        类名映射
resource-mapping.txt                  资源名映射
merge-report.txt                      合并范围与覆盖记录（通过也保留）
link-check.txt                        aapt2 引用检查结果
self-check.txt                        合并后自检
self-check-after-rename.txt           改名后自检
keep-verify.txt                       keep 验证
work/                                 中间文件（生成的 R8 规则等）；失败时保留，用于排查
```

### 6.2 发布

```bash
./gradlew :library:moltPublishAarPackageReleaseToMavenLocal
```

放进本地仓库的四个文件：

```
com/example/sdk/my-sdk/1.2.0/
    my-sdk-1.2.0.aar
    my-sdk-1.2.0.pom
    my-sdk-1.2.0-r8-mapping.txt            ← classifier 附件
    my-sdk-1.2.0-resource-mapping.txt      ← classifier 附件
```

mapping 不在 POM 里（classifier 本来就不进 POM），消费方要显式拉：

```kotlin
// com.example.sdk:my-sdk:1.2.0:r8-mapping@txt
```

发到远端仓库请复用同样的坐标，或用 `maven-publish` 引用 `build/molt-aar/<variant>/` 里的文件。

---

## 7. 容易踩的坑

按"现象 → 原因 → 处理"排列。

| 现象 | 原因 | 处理 |
|---|---|---|
| 你的构建全绿，消费方打包后崩溃 | 只写了 `proguard-rules.pro`，没写 `consumer-rules.pro` | 两份都写；见 5.1 / 5.2 |
| 宿主找不到你的 Activity / View | 组件改名了，宿主按名引用断了 | 把组件 / View 加进 `excludePatterns` |
| `资源冲突：string/xxx 在 A 与 B 中定义不同` | 两个被合并模块定义了同一个资源名 | 消除重复定义，或 `conflictPolicy.set("firstWins")` |
| `开启了 isMinifyEnabled，但它参与 aarPackage 合并` | 双重 R8 | 关掉 AGP 的 `minifyEnabled` |
| `开启了 aarPackage 但没声明任何组件/View 排除项` | 公开面未声明 | 配 `excludePatterns`，或关闭 `componentRename`/`viewRename` |
| `这些 -keep class 只写在了工程的 proguard 规则里` | 漏写 consumer-rules | 同步写进 `consumer-rules.pro` |
| `产物版本未设置（当前为 "unspecified"）` | 没设 `version` | 在 build.gradle 里写 `version = '1.0.0'` |
| `No signature of method: java.lang.String.set()` | 还在写 `aarPackage { version.set(...) }` | 改成项目级 `version = '...'` |
| `aarPackage.mode 无法识别` | 值写错了 | 只接受 `off` / `single` / `merge` |
| `compileOnly` 的工程依赖被指名告警 | 既不合并也不进 POM | 改成 `api` / `implementation`，或确认由消费方提供 |
| 资源名混淆后外部按名取不到了 | 它在边界内 | 要对外可见就放进 `keep.xml` |

### 7.1 两类资源冲突

| 类型 | 场景 | 处理 |
|---|---|---|
| **合并内同名** | 两个被合并模块都定义 `string/app_name` 且内容不同 | `conflictPolicy`：`fail`（默认）或 `firstWins`（入口优先） |
| **跨包撞名** | 两个独立混淆的 SDK 短名撞车 | 已从结构上消除：资源名带 namespace 派生的两字母指纹 |

合并内同名是 Android 的覆盖语义，改名解决不了（两个模块引用的是同一个条目）。用 `firstWins` 时看 `merge-report.txt` 的 `override:` 行。

### 7.2 外部依赖不在整包 R8 的视野里

整包 R8 只处理合并进来的类；未内联的 Maven 依赖完全不可见（靠 `-dontwarn` 掩盖）。这是合理的——它们由消费方的 R8 处理——但要清楚边界：

| | 收缩范围 |
|---|---|
| app 的 R8 | 全图（含 androidx） |
| 整包的 R8 | **仅合并包内** |

### 7.3 `resourceObfuscate.renameXmlFiles` 已废弃

设了不生效，只告警。资源名混淆改由产物阶段完成（AAR 走合并包，app 走 `resources.arsc`），能力更全：能改名 values、`res/raw`，也能同步代码里的 R 引用。

---

## 8. 与 app 通道的差异

| 能力 | app | library 整包 |
|---|---|---|
| Junk / 资源 overlay / keep.xml / Fog | ✅ | ✅ |
| 字符串加密 / nop 扰动 / assets 保护 | ✅ | ✅ |
| 资源名混淆 | ✅（arsc 层） | ✅（名字层 + 指纹） |
| 组件 / View 改名 | ✅ | ✅ |
| R8（shrink + 类名） | ✅（AGP） | ✅（molt 调用） |
| keep 验包 | ✅（APK/AAB） | ✅（AAR） |
| mapping 输出 | ✅ | ✅ |
| 引用闭合自检 | ✅（aapt2 link 天然保证） | ✅（aapt2 link 检查） |
| **签名 / 对齐** | ✅ | ❌ AAR 不签名 |
| **Baseline Profile** | ✅ | ❌ 是 APK 概念 |
| **Crashlytics 上传** | ✅ | ❌ 没有消费方上下文 |

---

## 9. 规模与内存

实测（2026-11-27，AGP 8.0.2 / Gradle 8.13）：

| 场景 | 结果 |
|------|------|
| 2321 个资源（1500 drawable + 800 string + 原有） | 整包 15 秒，R.txt 覆盖 2321 条、缺失 0，宿主工程消费通过 |
| 200 MB 单个 asset | `-Xmx512m` 失败；`-Xmx768m` 起通过 |

**建议**：峰值内存约为**最大单条目体积的 3 倍**。几百 MB 的 asset（模型、视频）请把
Gradle 堆调到 `-Dorg.gradle.jvmargs=-Xmx2g` 以上；资源数量本身不敏感（几千个资源仍然是秒级）。

## 9. 已知限制

1. **mapping 需要消费方自行合并**：SDK 的 mapping 与宿主自己的 mapping 是两份，retrace 时都要提供。
2. **资源指纹只有两个字母**（676 个分区）：两个 SDK 撞同一指纹且随机部分也相同的概率约 7e-7。
3. **名字级，不是 ID 级**：AAR 里没有 `resources.arsc`，资源表由消费方 link 时合成。
4. **`excludeDeps` 排除的模块不会进 POM**：需要它出现在 POM 里，请用正常的 `implementation` 声明。
5. **单模块模式的引用检查只能告警**：包外引用在该模式下是合法的。
6. **工程依赖没有 Maven 坐标**：所以有工程内依赖时只能用 `merge`。

---

## 设计背景

为什么这么设计、排除了哪些方案、每个决策的依据与实测数据，见 [设计说明](design/LIBRARY-DESIGN.zh-CN.md)。

三通道的完整能力矩阵见 [CHANNEL-MATRIX.zh-CN.md](CHANNEL-MATRIX.zh-CN.md)。
