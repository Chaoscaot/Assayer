package de.chaoscaot.assayer.internal.engine

import java.io.File

/**
 * Finds the config the Gradle plugin wrote when a test runner other than Gradle (IntelliJ's own
 * runner, for example) starts the engine without the `assayer.config` system property.
 */
internal object ConfigFinder {
    private const val CONFIG = "build/assayer/config.properties"
    private val SETTINGS = listOf("settings.gradle.kts", "settings.gradle")

    /**
     * The nearest `build/assayer/config.properties` above where [specs] were loaded from, else above
     * the working directory. The search stops at the root of the Gradle build.
     */
    fun find(specs: Collection<Class<*>>): File? {
        val fromSpecs = specs.mapNotNull { location(it)?.let(::nearest) }.distinct()
        check(fromSpecs.size <= 1) {
            "These specs belong to different Gradle projects, each with its own Assayer config: " +
                "${fromSpecs.joinToString()}. Run one project's specs at a time."
        }
        val config = fromSpecs.singleOrNull() ?: nearest(File(System.getProperty("user.dir")))
        if (config != null) warnIfStale(config, specs)
        return config
    }

    fun missing(specs: Collection<Class<*>>): String =
        "No Assayer config found. The Assayer Gradle plugin writes it to $CONFIG; run the specs with " +
            "Gradle (./gradlew test). For IntelliJ's own test runner, run ./gradlew assayerConfig first " +
            "and the engine finds it, or pass -Dassayer.config=<path>. Searched above " +
            (specs.mapNotNull(::location) + File(System.getProperty("user.dir"))).distinct().joinToString() + "."

    private fun location(cls: Class<*>): File? =
        runCatching { File(cls.protectionDomain.codeSource.location.toURI()) }.getOrNull()

    private fun nearest(start: File): File? {
        var dir: File? = start.absoluteFile
        while (dir != null) {
            File(dir, CONFIG).takeIf { it.isFile }?.let { return it }
            if (SETTINGS.any { File(dir, it).isFile }) return null
            dir = dir.parentFile
        }
        return null
    }

    /**
     * The server runs the plugin jar and test classes the config names, which the last Gradle run
     * built. Classes compiled after that run (by the IDE) mean the server may run older code.
     */
    private fun warnIfStale(config: File, specs: Collection<Class<*>>) {
        val written = config.lastModified()
        val newer = specs.filter { cls ->
            val classFile = runCatching { cls.getResource(cls.name.substringAfterLast('.') + ".class")?.toURI()?.let(::File) }.getOrNull()
            classFile != null && classFile.lastModified() > written
        }
        if (newer.isEmpty()) return
        System.err.println(
            "[Assayer] ${newer.joinToString { it.simpleName }} changed after Gradle wrote $config. The server " +
                "runs the plugin jar and test classes of that Gradle run; run ./gradlew assayerConfig to update them.",
        )
    }
}
