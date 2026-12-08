// 纯 JVM 通道回归模块：验证统一 plugin id 在 java-library 上自动分流到 JAR 通道。
// 不依赖 Android/AGP；回归脚本把当前插件发布为 1.4.0 到 mavenLocal，本模块即可解析。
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
    cffEnabled.set(true)
    // internal 名（斜杠）。SecretFixture 的方法会被 CFF 平坦化（多分支、无循环）。
    includeClasses.set(listOf("com/example/molt/jvm/SecretFixture"))

    stringEncryptEnabled.set(true)
    seed.set(7)
    projectPackagePrefixes.set(listOf("com.example.molt.jvm"))

    // 类名改名默认关（反射/ServiceLoader 风险）；单测已覆盖其真 JVM 验证。
}
