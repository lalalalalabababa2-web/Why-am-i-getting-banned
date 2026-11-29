plugins {
    id("com.android.application")
}

// Each CI run gets a higher version code, so a new APK installs over the old one.
val buildNumber: Int = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "app.nightstrap"

    // 37.2 because androidx.core 1.19 asks for it (the same as Offline AI); targetSdk stays 36.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.nightstrap"
        minSdk = 28
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // The repository's public key (ci/README.md explains why it is public), so every build
    // installs as an update to the last. NIGHTSTRAP_KEYSTORE and friends switch to a private one.
    signingConfigs {
        create("release") {
            storeFile = rootProject.file(System.getenv("NIGHTSTRAP_KEYSTORE") ?: "../ci/offline-ai.jks")
            storePassword = System.getenv("NIGHTSTRAP_KEYSTORE_PASSWORD") ?: "offline-ai"
            keyAlias = System.getenv("NIGHTSTRAP_KEY_ALIAS") ?: "offline-ai"
            keyPassword = System.getenv("NIGHTSTRAP_KEY_PASSWORD") ?: "offline-ai"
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

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    // The JVM tests (Robolectric) start the real activity and draw each tab to a PNG.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.19.0")
    // Shizuku: runs shell commands as the adb shell user, no root needed.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}
