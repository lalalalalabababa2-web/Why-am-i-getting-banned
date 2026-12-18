// FF Tracker: its own Gradle build, separate from Offline AI, run with the repository's wrapper:
//   ./gradlew -p ffoverlay :app:assembleRelease
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FFTracker"
include(":app")
