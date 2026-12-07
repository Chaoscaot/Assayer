package de.chaoscaot.assayer.common

import java.util.Properties

/** This Assayer release and the Paper versions it supports, from the resource its build generates. */
internal data class BuildInfo(
    val version: String,
    val group: String,
    /** The default `paperVersion`: the newest supported one. */
    val paperVersion: String,
    val junitPlatformMin: String,
    /** Supported Paper versions, oldest first. */
    val releases: Map<String, PaperRelease>,
) {
    companion object {
        fun load(): BuildInfo {
            val v = Properties().apply { BuildInfo::class.java.getResourceAsStream("/assayer-paper-versions.properties")!!.use { load(it) } }
            val releases = v.getProperty("versions").split(',').associateWith { version ->
                PaperRelease(
                    version, v.getProperty("$version.artifact"), v.getProperty("$version.build").toInt(),
                    v.getProperty("$version.channel"), v.getProperty("$version.java").toInt(),
                )
            }
            return BuildInfo(v.getProperty("version"), v.getProperty("group"), v.getProperty("paperVersion"), v.getProperty("junitPlatformMin"), releases)
        }
    }
}

/**
 * A supported Paper version: the harness [artifact] built for it, the [build] used by default, and
 * the oldest [java] it runs on.
 */
internal data class PaperRelease(val version: String, val artifact: String, val build: Int, val channel: String, val java: Int) {
    /** The paper-api version for [build]. Before 26.1 Paper published one snapshot per Minecraft version. */
    fun api(build: Int): String = if (version.startsWith("1.")) "$version-R0.1-SNAPSHOT" else "$version.build.$build-$channel"
}
