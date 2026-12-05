import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("mctest.kotlin")
    `java-gradle-plugin`
    `maven-publish`
}

gradlePlugin {
    plugins {
        create("mctestharness") {
            id = "de.maxsp.mctestharness"
            implementationClass = "de.maxsp.mctest.gradle.McTestHarnessPlugin"
            displayName = "McTestHarness"
            description = "Runs Kotlin DSL tests for Paper plugins inside a real Paper server"
        }
    }
}

// Gradle loads plugins on the daemon JVM and reads their Kotlin metadata with its embedded compiler.
java.toolchain.languageVersion = JavaLanguageVersion.of(25)
tasks.withType<JavaCompile>().configureEach { options.release = 17 }
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjdk-release=17")
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
    }
}

tasks.processResources {
    val props = mapOf(
        "version" to project.version.toString(),
        "group" to project.group.toString(),
        "paperVersion" to PaperTarget.VERSION,
        "paperBuild" to PaperTarget.BUILD.toString(),
        "paperApi" to PaperTarget.API,
    )
    inputs.properties(props)
    filesMatching("mctestharness-build.properties") { expand(props) }
}
