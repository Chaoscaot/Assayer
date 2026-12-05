package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.util.Properties

/**
 * Settings written by the Gradle plugin (`assayerConfig` task) and passed to the test JVM through
 * the `assayer.config` system property.
 */
internal data class HarnessConfig(
    val java: File,
    val paperJar: File,
    val serverDir: File,
    val bundlerRepoDir: File?,
    val pluginJars: List<File>,
    val serverClasspath: List<File>,
    val jvmArgs: List<String>,
    val serverProperties: Map<String, String>,
    val startupTimeoutSeconds: Long,
    val shutdownTimeoutSeconds: Long,
    val freshWorld: Boolean,
    val showServerOutput: Boolean,
    val eulaAccepted: Boolean,
) {
    companion object {
        fun load(): HarnessConfig {
            val path = System.getProperty("assayer.config")
                ?: error(
                    "assayer.config is not set. PaperSpecs run inside a Paper server started by the " +
                        "Assayer Gradle plugin; run them with Gradle (e.g. ./gradlew test).",
                )
            val p = Properties().apply { File(path).reader().use { load(it) } }
            fun files(key: String) = p.getProperty(key, "").split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
            return HarnessConfig(
                java = File(p.getProperty("java")),
                paperJar = File(p.getProperty("paperJar")),
                serverDir = File(p.getProperty("serverDir")),
                bundlerRepoDir = p.getProperty("bundlerRepoDir")?.takeIf { it.isNotBlank() }?.let(::File),
                pluginJars = files("pluginJars"),
                serverClasspath = files("serverClasspath"),
                jvmArgs = p.getProperty("jvmArgs", "").split('\n').filter { it.isNotBlank() },
                serverProperties = p.stringPropertyNames().filter { it.startsWith("server.") }
                    .associate { it.removePrefix("server.") to p.getProperty(it) },
                startupTimeoutSeconds = p.getProperty("startupTimeoutSeconds", "300").toLong(),
                shutdownTimeoutSeconds = p.getProperty("shutdownTimeoutSeconds", "60").toLong(),
                freshWorld = p.getProperty("freshWorld", "true").toBoolean(),
                showServerOutput = p.getProperty("showServerOutput", "false").toBoolean(),
                eulaAccepted = p.getProperty("eula", "false").toBoolean(),
            )
        }
    }
}
