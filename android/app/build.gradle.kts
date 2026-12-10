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
        // every build is newer than the one before it, so Android installs it over the old one
        val build = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionCode = build
        versionName = "0.2-test$build"
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        // the key of the workflow, the same for every build (see .github/workflows/android-apk.yml)
        System.getenv("NX_KEYSTORE")?.let { path ->
            create("nx") {
                storeFile = file(path.replaceFirst("~", System.getProperty("user.home")))
                // the password of a key kept in the secrets of the repository, or the one of the
                // key the workflow makes when there is none
                val password = System.getenv("NX_KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() } ?: "nxpress-test"
                storePassword = password
                keyAlias = "nxpress"
                keyPassword = password
            }
        }
    }
    buildTypes {
        getByName("debug") { signingConfigs.findByName("nx")?.let { signingConfig = it } }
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
