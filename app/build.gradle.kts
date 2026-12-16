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
        versionCode = 11
        versionName = "1.8.1"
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

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    // Two editions from one code base. Plus adds keyword search of Gmail, Yahoo and other mail (Inbox, Sent/Outbox)
    // and of the phone's synced contacts. Different app ids, so both can be installed side by side.
    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
            buildConfigField("boolean", "PLUS", "false")
            resValue("string", "app_name", "Names Miner")
        }
        create("plus") {
            dimension = "edition"
            applicationIdSuffix = ".plus"
            buildConfigField("boolean", "PLUS", "true")
            resValue("string", "app_name", "Names Miner Plus")
        }
        // EmailContacts on the phone: just the keyword mail and contacts search, no SMS permissions.
        create("emailcontacts") {
            dimension = "edition"
            applicationIdSuffix = ".emailcontacts"
            buildConfigField("boolean", "PLUS", "true")
            resValue("string", "app_name", "EmailContacts")
        }
    }
    sourceSets {
        getByName("emailcontacts").java.srcDir("src/plus/java")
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
