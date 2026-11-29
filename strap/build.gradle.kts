// Its own Gradle build, separate from Offline AI, on the same toolchain:
// Gradle 9.7.1 (the repository's wrapper: ./gradlew -p strap), AGP 9.4.0, Kotlin 2.4.20.
plugins {
    id("com.android.application") version "9.4.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}
