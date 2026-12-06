plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Every GitHub build gets a higher number, so Android sees it as an update
val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.engel.chat"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.engel.chat"
        minSdk = 26
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.$runNumber"
    }

    // Same key on every build = Android lets new APKs update the old app
    // and keeps its data (including your login)
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/app.jks")
            storePassword = "android123"
            keyAlias = "app"
            keyPassword = "android123"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
