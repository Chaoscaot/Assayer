package de.chaoscaot.assayer.internal.engine

import java.io.File

/**
 * Finds the config the Gradle plugin wrote when a test runner other than Gradle (IntelliJ's own
 * runner, for example) starts the engine without the `assayer.config` system property.
 */
internal object ConfigFinder {
    private const val CONFIG = "build/assayer/config.properties"
    /** A Gradle project's directory: the search ends there, so one project never takes another's config. */
    private val PROJECT_FILES = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")
    private val SETTINGS = listOf("settings.gradle.kts", "settings.gradle")

    /** Where one search from [start] ended: the config, or the project directory it stopped at. */
    private class Search(val start: File, val config: File?, val stoppedAt: File?)

    /**
     * The nearest `build/assayer/config.properties` above where [specs] were loaded from, within one
     * Gradle project. Null when some specs' projects have one and others' don't.
     */
    fun find(specs: Collection<Class<*>>): File? {
        val (fromSpecs, fromWorkingDir) = search(specs)
        val configs = fromWorkingDir?.let { listOf(it.config) } ?: fromSpecs.map { it.config }
        if (configs.isEmpty() || null in configs) return null
        val distinct = configs.filterNotNull().distinct()
        check(distinct.size == 1) {
            "These specs belong to different Gradle projects, each with its own Assayer config: " +
                "${distinct.joinToString()}. Run one project's specs at a time."
        }
        return distinct.single().also { warnIfStale(it, specs) }
    }

    fun missing(specs: Collection<Class<*>>): String {
        val (fromSpecs, fromWorkingDir) = search(specs)
        val searched = fromSpecs.filter { it.config == null } + listOfNotNull(fromWorkingDir)
        return "No Assayer config found. The Assayer Gradle plugin writes it to $CONFIG; run the specs with " +
            "Gradle (./gradlew test). For IntelliJ's own test runner, run ./gradlew assayerConfig first " +
            "and the engine finds it, or pass -Dassayer.config=<path>. Searched above " +
            searched.map { it.start }.distinct().joinToString() + "."
    }

    /**
     * One search per spec location, and one from the working directory (the module, by default) when
     * all of those reached the build's root without a config: then the classes sit outside every
     * project, as in IntelliJ's project-level `out/`. Only a config inside that build counts.
     */
    private fun search(specs: Collection<Class<*>>): Pair<List<Search>, Search?> {
        val fromSpecs = specs.mapNotNull(::location).map(::search)
        if (fromSpecs.any { it.config != null }) return fromSpecs to null
        val roots = fromSpecs.mapNotNull { it.stoppedAt }
        if (roots.any { root -> SETTINGS.none { File(root, it).isFile } }) return fromSpecs to null
        val fromWorkingDir = search(File(System.getProperty("user.dir")))
        val inBuild = fromWorkingDir.config?.let { config -> roots.all { config.startsWith(it) } } ?: true
        return fromSpecs to if (inBuild) fromWorkingDir else Search(fromWorkingDir.start, null, null)
    }

    private fun location(cls: Class<*>): File? =
        runCatching { File(cls.protectionDomain.codeSource.location.toURI()) }.getOrNull()

    private fun search(start: File): Search {
        var dir: File? = start.absoluteFile
        while (dir != null) {
            File(dir, CONFIG).takeIf { it.isFile }?.let { return Search(start, it, null) }
            if (PROJECT_FILES.any { File(dir, it).isFile }) return Search(start, null, dir)
            dir = dir.parentFile
        }
        return Search(start, null, null)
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
            "[Assayer] ${newer.joinToString { it.simpleName }} compiled after Gradle wrote $config. The server " +
                "runs the plugin jar and test classes of that Gradle run, which may be older; run the Gradle task " +
                "assayerConfig before the tests to update them.",
        )
    }
}
