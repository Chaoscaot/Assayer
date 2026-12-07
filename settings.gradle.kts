pluginManagement { includeBuild("build-logic") }
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}
rootProject.name = "assayer"
include("harness", "client-agent", "gradle-plugin", "maven-plugin")
// The harness for each older Paper line (PaperTarget.LINES), published as harness-<line>.
file("harness/lines").listFiles().orEmpty().filter { it.resolve("build.gradle.kts").isFile }.forEach { dir ->
    include("harness-${dir.name}")
    project(":harness-${dir.name}").projectDir = dir
}
