// 单模块模式（mode=single）的回归基线：没有工程内依赖，能独立产出受保护的 AAR。
plugins {
    id("com.android.library")
    id("io.github.amsonix.molt")
}

group = "com.example.shell.solo"
version = "1.0.0"

android {
    namespace = "com.example.shell.solo"
    compileSdk = 33
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles("proguard-rules.pro")
        }
    }
}

molt {
    componentRename.enabled.set(true)
    componentRename.excludePatterns.set(listOf("com.example.shell.solo.SoloActivity"))
    viewRename.enabled.set(true)
    aarPackage {
        mode.set("single")
        minifyEnabled.set(true)
    }
}
