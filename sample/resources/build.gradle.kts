plugins {
    id("com.android.library")
    id("io.github.amsonix.molt")
}

android {
    namespace = "com.example.shell.res"
    compileSdk = 33

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

}

molt {
    enabledBuildTypes.set(listOf("release"))
    seed.set(7)
    junkCode.profile.set("light")
    junkCode.activityCountPerPackage.set(1)
    junkCode.mergeJunkManifest.set(true)
    resourceObfuscate.renameResourceNames.set(true)
    resourceObfuscate.injectXmlJunk.set(false)
    resourceObfuscate.imageAntiDetect.set(false)
    bundleResourceObfuscate.enabled.set(true)
    bundleResourceObfuscate.obfuscateApk.set(true)
    componentRename.enabled.set(true)
    viewRename.enabled.set(true)
    allowUnsignedOutput.set(true)
    syncBaselineProfile.set(false)
    stringEncrypt.enabled.set(true)
    stringEncrypt.key.set("6a09e667f3bcc908b2fb1366ea957d3e")
    dexPerturb.enabled.set(true)
    dexPerturb.intensity.set("medium")
    assetsEncrypt.enabled.set(true)
    assetsEncrypt.filePatterns.set(listOf("config.json"))
    assetsProtect.enabled.set(true)
    assetsProtect.filePatterns.set(listOf("*.json"))
    assetsProtect.junkFileCount.set(2)

}

dependencies { implementation(project(":core")) }
