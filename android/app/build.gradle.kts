plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.nxpress"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.nxpress"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-test"
        ndk { abiFilters += "arm64-v8a" }
    }
    packaging {
        // the Go program must sit on disk to be run
        jniLibs { useLegacyPackaging = true }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
