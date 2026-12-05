pluginManagement {
    // Use the harness from this repository instead of a published release.
    includeBuild("../..")
    repositories { gradlePluginPortal(); mavenCentral() }
}
includeBuild("../..")

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}
rootProject.name = "monorepo"
// A shared library plugin and a plugin that depends on it, built side by side.
include("shared", "plugin")
