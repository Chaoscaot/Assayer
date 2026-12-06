package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.util.Properties

/**
 * Settings written by the Gradle plugin (`assayerConfig` task) and passed to the test JVM through
 * the `assayer.config` system property. Other test runners find the file through [ConfigFinder].
 */
internal data class HarnessConfig(
    val java: File,
    val paperJar: File,
    /** The Minecraft version of [paperJar]; null in configs written before Assayer recorded it. */
    val paperVersion: String?,
    val serverDir: File,
    val bundlerRepoDir: File?,
    val pluginJars: List<File>,
    val serverClasspath: List<File>,
    val jvmArgs: List<String>,
    val serverArgs: List<String>,
    val serverFiles: List<File>,
    /** serverFiles roots that may be missing (the default src/test/server). */
    val optionalServerFiles: List<File>,
    val worldTemplate: File?,
    val serverProperties: Map<String, String>,
    val worldName: String,
    val startupTimeoutSeconds: Long,
    val shutdownTimeoutSeconds: Long,
    val freshWorld: Boolean,
    val showServerOutput: Boolean,
    val eulaAccepted: Boolean,
    val parallelServers: Int,
    val fastForwardTicks: Boolean,
) {
    companion object {
        /** Reads the file `assayer.config` names, or else the one [ConfigFinder] finds for [specs]. */
        fun load(specs: Collection<Class<*>>): HarnessConfig {
            val path = System.getProperty("assayer.config") ?: ConfigFinder.find(specs)?.path
                ?: error(
                    ConfigFinder.missing(specs),
                )
            // Read through NIO, which lets another Gradle run replace the file meanwhile, also on Windows.
            val p = Properties().apply { java.nio.file.Files.newBufferedReader(File(path).toPath()).use { load(it) } }
            fun files(key: String) = p.getProperty(key, "").split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
            return HarnessConfig(
                java = File(p.getProperty("java")),
                paperJar = File(p.getProperty("paperJar")),
                paperVersion = p.getProperty("paperVersion")?.takeIf { it.isNotBlank() },
                serverDir = File(p.getProperty("serverDir")),
                bundlerRepoDir = p.getProperty("bundlerRepoDir")?.takeIf { it.isNotBlank() }?.let(::File),
                pluginJars = files("pluginJars"),
                serverClasspath = files("serverClasspath"),
                jvmArgs = lines(p.getProperty("jvmArgs", "")),
                serverArgs = lines(p.getProperty("serverArgs", "")),
                serverFiles = files("serverFiles"),
                optionalServerFiles = files("optionalServerFiles"),
                worldTemplate = p.getProperty("worldTemplate")?.takeIf { it.isNotBlank() }?.let(::File),
                serverProperties = p.stringPropertyNames().filter { it.startsWith("server.") }
                    .associate { it.removePrefix("server.") to p.getProperty(it) },
                worldName = p.getProperty("worldName", "world"),
                startupTimeoutSeconds = p.getProperty("startupTimeoutSeconds", "300").toLong(),
                shutdownTimeoutSeconds = p.getProperty("shutdownTimeoutSeconds", "60").toLong(),
                freshWorld = p.getProperty("freshWorld", "true").toBoolean(),
                showServerOutput = p.getProperty("showServerOutput", "false").toBoolean(),
                eulaAccepted = p.getProperty("eula", "false").toBoolean(),
                parallelServers = p.getProperty("parallelServers", "1").toInt(),
                fastForwardTicks = p.getProperty("fastForwardTicks", "false").toBoolean(),
            )
        }

        private fun lines(value: String) = value.split('\n').filter { it.isNotBlank() }
    }
}
