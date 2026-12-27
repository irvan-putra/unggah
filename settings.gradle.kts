pluginManagement {
    repositories {
        google()
        mavenCentral()
        // cacah, our JaCoCo fork: the tooling is pinned to a tag in app/build.gradle.kts, and
        // JitPack is where that tag is published.
        maven { url = uri("https://jitpack.io") }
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

rootProject.name = "unggah"
include(":app")
