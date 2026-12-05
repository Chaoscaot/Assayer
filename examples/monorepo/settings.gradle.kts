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
// A shared library plugin, a plugin that depends on it, and a plugin.yml plugin with `libraries:`.
include("shared", "plugin", "libraries")
