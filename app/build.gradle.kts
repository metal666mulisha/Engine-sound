plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "au.tyson.railmap"
    compileSdk = 34
    defaultConfig {
        applicationId = "au.tyson.railmap"
        minSdk = 26
        targetSdk = 34
        versionCode = 212
        versionName = "2.12"
    }
    signingConfigs {
        getByName("debug") {
            // fixed key so new builds install over the old one and keep your loaded network
            storeFile = file("railmap-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
}
