pluginManagement {
    repositories {
        google { content { includeGroupByRegex("androidx.*|com\\.android.*|com\\.google.*") } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google { content { includeGroupByRegex("androidx.*|com\\.android.*|com\\.google\\.(android|firebase).*") } }
        mavenCentral()
    }
}
rootProject.name = "aurora-android"
include(":core")
// `-PcoreOnly` builds and tests the shared logic without an Android SDK.
if (providers.gradleProperty("coreOnly").orNull == null) include(":app")
