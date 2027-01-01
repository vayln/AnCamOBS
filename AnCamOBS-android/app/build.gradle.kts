plugins {
    id("com.android.application")
}

android {
    namespace = "com.ancamobs.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ancamobs.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "1.1.0"
    }

    signingConfigs {
        create("release") {
            val ksFile = rootProject.file("ancamobs-release.jks")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("ANCAM_STORE_PASS") ?: "ancamobs2026"
                keyAlias = System.getenv("ANCAM_KEY_ALIAS") ?: "ancamobs"
                keyPassword = System.getenv("ANCAM_KEY_PASS") ?: "ancamobs2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (rootProject.file("ancamobs-release.jks").exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
