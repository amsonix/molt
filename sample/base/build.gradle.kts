plugins { id("com.android.library") }

android {
    namespace = "com.example.shell.base"
    compileSdk = 33
    defaultConfig { minSdk = 24 }
    buildTypes { release { isMinifyEnabled = false } }
}
