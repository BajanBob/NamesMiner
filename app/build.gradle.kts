plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.namesminer.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.namesminer.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.4.1"
    }

    // One fixed signing key so each new build installs over the previous one.
    signingConfigs {
        getByName("debug") {
            storeFile = file("namesminer-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
