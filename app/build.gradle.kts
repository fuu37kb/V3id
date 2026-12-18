plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.layarid.gametranslator"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.layarid.gametranslator"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.1.0"

        // Pangkas arsitektur lama agar ukuran APK tetap ramping
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // OCR Offline Ringan (Hanya script Latin untuk Bahasa Inggris)
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // Mesin Terjemahan Offline (Hanya mengunduh paket EN -> ID)
    implementation("com.google.mlkit:translate:17.0.3")
}
