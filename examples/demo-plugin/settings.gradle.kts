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
rootProject.name = "demo-plugin"
