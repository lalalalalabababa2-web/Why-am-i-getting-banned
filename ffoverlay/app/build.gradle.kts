plugins {
    id("com.android.application")
}

val buildNumber: Int = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "app.fftracker.overlay"

    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "app.fftracker.overlay"
        minSdk = 30
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
        ndk {
            // ONNX Runtime ships four ABIs; phones that run Free Fire well are all 64-bit ARM.
            abiFilters += listOf("arm64-v8a")
        }
    }

    // The repository's fixed key (see ci/README.md), so each build installs over the last.
    signingConfigs {
        create("release") {
            storeFile = rootProject.file("../ci/offline-ai.jks")
            storePassword = "offline-ai"
            keyAlias = "offline-ai"
            keyPassword = "offline-ai"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        noCompress += "onnx"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
