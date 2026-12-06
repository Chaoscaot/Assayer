package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.util.Properties

/**
 * Settings written by the Gradle plugin (`assayerConfig` task) and passed to the test JVM through
 * the `assayer.config` system property. Other test runners find the file through [ConfigFinder].
 */
internal class HarnessConfig(private val p: Properties) {
    private fun files(key: String) = p.getProperty(key, "").split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(::File)
    private fun lines(key: String) = p.getProperty(key, "").split('\n').filter { it.isNotBlank() }
    private fun optional(key: String) = p.getProperty(key)?.takeIf { it.isNotBlank() }

    val java = File(p.getProperty("java"))
    val paperJar = File(p.getProperty("paperJar"))
    /** The Minecraft version of [paperJar]; null in configs written before Assayer recorded it. */
    val paperVersion = optional("paperVersion")
    val serverDir = File(p.getProperty("serverDir"))
    val bundlerRepoDir = optional("bundlerRepoDir")?.let(::File)
    val pluginJars = files("pluginJars")
    val serverClasspath = files("serverClasspath")
    val jvmArgs = lines("jvmArgs")
    val serverArgs = lines("serverArgs")
    val serverFiles = files("serverFiles")
    /** serverFiles roots that may be missing (the default src/test/server). */
    val optionalServerFiles = files("optionalServerFiles")
    val worldTemplate = optional("worldTemplate")?.let(::File)
    val serverProperties = p.stringPropertyNames().filter { it.startsWith("server.") }.associate { it.removePrefix("server.") to p.getProperty(it) }
    val worldName: String = p.getProperty("worldName", "world")
    val startupTimeoutSeconds = p.getProperty("startupTimeoutSeconds", "300").toLong()
    val shutdownTimeoutSeconds = p.getProperty("shutdownTimeoutSeconds", "60").toLong()
    val freshWorld = p.getProperty("freshWorld", "true").toBoolean()
    val showServerOutput = p.getProperty("showServerOutput", "false").toBoolean()
    val eulaAccepted = p.getProperty("eula", "false").toBoolean()
    val parallelServers = p.getProperty("parallelServers", "1").toInt()
    val fastForwardTicks = p.getProperty("fastForwardTicks", "false").toBoolean()

    companion object {
        /** Reads the file `assayer.config` names, or else the one [ConfigFinder] finds for [specs]. */
        fun load(specs: Collection<Class<*>>): HarnessConfig {
            val path = System.getProperty("assayer.config") ?: ConfigFinder.find(specs)?.path ?: error(ConfigFinder.missing(specs))
            // Read through NIO, which lets another Gradle run replace the file meanwhile, also on Windows.
            return HarnessConfig(Properties().apply { java.nio.file.Files.newBufferedReader(File(path).toPath()).use { load(it) } })
        }
    }
}
