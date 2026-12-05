pluginManagement { includeBuild("build-logic") }
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}
rootProject.name = "mctestharness"
include("harness", "gradle-plugin")
