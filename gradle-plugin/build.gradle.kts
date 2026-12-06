import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("assayer.kotlin")
    id("assayer.publish-gradle-plugin")
}

dependencies {
    // Reads plugin.yml the way Paper does.
    implementation("org.yaml:snakeyaml:2.6")
}

gradlePlugin {
    website = "https://github.com/Chaoscaot/Assayer"
    vcsUrl = "https://github.com/Chaoscaot/Assayer.git"
    plugins {
        create("assayer") {
            id = "de.chaoscaot.assayer"
            implementationClass = "de.chaoscaot.assayer.gradle.AssayerPlugin"
            displayName = "Assayer"
            description = "Runs Kotlin DSL tests for Paper plugins inside a real Paper server"
            tags = listOf("minecraft", "paper", "testing", "junit", "kotlin")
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
        "junitPlatformMin" to JUnitTarget.MIN,
    )
    inputs.properties(props)
    filesMatching("assayer-build.properties") { expand(props) }
}
