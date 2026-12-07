import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// What the Gradle and Maven plugins share: the sources in plugin-common, Java 17 bytecode, and this
// build's coordinates and supported Paper versions as a resource.
plugins { id("assayer.kotlin") }

sourceSets.named("main") { kotlin.srcDir(rootProject.layout.projectDirectory.dir("plugin-common/src/main/kotlin")) }

dependencies {
    // Reads plugin.yml the way Paper does.
    "implementation"("org.yaml:snakeyaml:2.6")
}

// Gradle loads plugins on the daemon JVM and reads their Kotlin metadata with its embedded
// compiler. The Maven plugin therefore also needs Maven to run on Java 17 or newer.
tasks.withType<JavaCompile>().configureEach { options.release = 17 }
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjdk-release=17")
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
    }
}

// This build's coordinates and the supported Paper versions, with the harness artifact, default
// build and Java for each.
val writePaperVersions by tasks.registering {
    val text = buildString {
        appendLine("version=${project.version}")
        appendLine("group=${project.group}")
        appendLine("paperVersion=${PaperTarget.VERSION}")
        appendLine("junitPlatformMin=${JUnitTarget.MIN}")
        appendLine("versions=" + PaperTarget.LINES.flatMap { it.releases }.joinToString(",") { it.version })
        for (line in PaperTarget.LINES) for (r in line.releases) {
            appendLine("${r.version}.artifact=${line.artifact}")
            appendLine("${r.version}.build=${r.build}")
            appendLine("${r.version}.channel=${r.channel}")
            appendLine("${r.version}.java=${line.java}")
        }
    }
    val out = layout.buildDirectory.dir("generated/paper-versions")
    inputs.property("text", text)
    outputs.dir(out)
    doLast { out.get().file("assayer-paper-versions.properties").asFile.apply { parentFile.mkdirs() }.writeText(text) }
}
sourceSets.named("main") { resources.srcDir(writePaperVersions) }
