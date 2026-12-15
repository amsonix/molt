// 纯 JVM 通道回归模块：验证统一 plugin id 在 java-library 上自动分流到 JAR 通道。
// 不依赖 Android/AGP；回归脚本把当前插件发布为 1.5.0 到 mavenLocal，本模块即可解析。
plugins {
    `java-library`
    id("io.github.amsonix.molt")
}

group = "com.example.molt"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

molt {
    enabled.set(findProperty("jvmEnabled")?.toString()?.toBoolean() ?: true)
    cffEnabled.set(true)
    // internal 名（斜杠）。SecretFixture 的方法会被 CFF 平坦化（多分支 + 一个循环方法）。
    includeClasses.set(listOf("com/example/molt/jvm/SecretFixture"))

    // 进阶参数可由 -P 覆盖，供回归验证（默认保持生产值）。
    maxInstructions.set(findProperty("jvmMaxInstructions")?.toString()?.toIntOrNull() ?: 120)
    maxBlocks.set(findProperty("jvmMaxBlocks")?.toString()?.toIntOrNull() ?: 12)
    skipLoops.set(findProperty("jvmSkipLoops")?.toString()?.toBoolean() ?: false)
    excludeMethods.set(
        findProperty("jvmExcludeMethods")?.toString()?.let { listOf(it) } ?: emptyList()
    )

    stringEncryptEnabled.set(true)
    // 1.6：seed 不再决定加密 key；回归用 -PjvmKey 验证 key 变化会改变密文。
    key.set(findProperty("jvmKey")?.toString() ?: "6a09e667f3bcc908b2fb1366ea957d3e")
    // 1.6 per-site 夹具：greeting/greetingAgain 两处相同字面量命中 pattern。
    perSitePatterns.set(listOf("hello-molt-jar-channel-secret"))

    seed.set(findProperty("jvmSeed")?.toString()?.toIntOrNull() ?: 7)
    projectPackagePrefixes.set(listOf("com.example.molt.jvm"))

    // 类名改名：显式映射 SecretFixture，Main 对它的引用由 ClassRemapper 同步改写。
    renameClasses.set(true)
    classMapping.put("com/example/molt/jvm/SecretFixture", "com/example/molt/jvm/Xf3")
}
