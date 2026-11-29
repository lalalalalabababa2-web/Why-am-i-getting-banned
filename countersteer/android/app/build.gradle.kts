plugins {
    id("com.android.application")
}

android {
    namespace = "app.countersteer"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.countersteer.game"
        // Vulkan 1.1 phones (Android 9+).
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the local debug key so the APK installs straight away.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Compressed in the APK (smaller download), unpacked at install.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Line up the Kotlin stdlib pieces that AndroidX pulls in at different versions.
    implementation(platform("org.jetbrains.kotlin:kotlin-bom:1.8.22"))
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.games:games-activity:4.4.0")
}
