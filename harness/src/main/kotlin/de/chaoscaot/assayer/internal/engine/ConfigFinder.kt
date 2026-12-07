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
            "and the engine finds it, or pass -Dassayer.config=<path>. In a Maven project, the assayer-maven-plugin " +
            "writes target/assayer/config.properties and passes it to Surefire. Searched above " +
            searched.map { it.start }.distinct().joinToString() + "."
    }

    /**
     * One search per spec location, and one from the working directory (the module, by default) when
     * every spec class sits in IntelliJ's project-level output (`<build root>/out`), outside every
     * project. Only a config of that same build counts.
     */
    private fun search(specs: Collection<Class<*>>): Pair<List<Search>, Search?> {
        val fromSpecs = specs.mapNotNull(::location).map(::search)
        if (fromSpecs.any { it.config != null }) return fromSpecs to null
        val root = fromSpecs.map { it.stoppedAt }.distinct().singleOrNull()
        val sharedOutput = root != null && isBuildRoot(root) && fromSpecs.all { it.start.startsWith(File(root, "out")) }
        if (fromSpecs.isNotEmpty() && !sharedOutput) return fromSpecs to null
        val fromWorkingDir = search(File(System.getProperty("user.dir")))
        val sameBuild = root == null || fromWorkingDir.config?.let { buildRoot(it) == root } ?: true
        return fromSpecs to if (sameBuild) fromWorkingDir else Search(fromWorkingDir.start, null, null)
    }

    private fun isBuildRoot(dir: File) = SETTINGS.any { File(dir, it).isFile }

    private fun buildRoot(file: File): File? = generateSequence(file.parentFile) { it.parentFile }.firstOrNull(::isBuildRoot)

    private fun location(cls: Class<*>): File? =
        runCatching { File(cls.protectionDomain.codeSource.location.toURI()).canonicalFile }.getOrNull()

    private fun search(from: File): Search {
        // Canonical, so paths through symlinks (/home -> /var/home) still compare equal.
        val start = from.canonicalFile
        var dir: File? = start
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
            "[Assayer] ${newer.joinToString { it.simpleName }} compiled after the build wrote $config. The server " +
                "runs the plugin jar and test classes of that build, which may be older; run the Gradle task " +
                "assayerConfig (Maven: process-test-classes) before the tests to update them.",
        )
    }
}
