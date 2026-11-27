plugins { id("com.android.library") }

android {
    namespace = "com.example.shell.core"
    compileSdk = 33
    defaultConfig { minSdk = 24 }
    buildTypes { release { isMinifyEnabled = false } }
}

dependencies { implementation(project(":base")) }
