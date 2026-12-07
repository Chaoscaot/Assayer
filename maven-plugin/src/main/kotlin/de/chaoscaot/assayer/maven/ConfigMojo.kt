package de.chaoscaot.assayer.maven

import de.chaoscaot.assayer.common.BuildInfo
import de.chaoscaot.assayer.common.HarnessConfigFile
import de.chaoscaot.assayer.common.TEST_JVM_ONLY
import de.chaoscaot.assayer.common.classFileJava
import de.chaoscaot.assayer.common.descriptorLibraries
import de.chaoscaot.assayer.common.downloadPaper
import org.apache.maven.artifact.Artifact
import org.apache.maven.execution.MavenSession
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugins.annotations.Component
import org.apache.maven.plugins.annotations.LifecyclePhase
import org.apache.maven.plugins.annotations.Mojo
import org.apache.maven.plugins.annotations.Parameter
import org.apache.maven.plugins.annotations.ResolutionScope
import org.apache.maven.project.MavenProject
import org.apache.maven.toolchain.ToolchainManager
import org.apache.maven.toolchain.ToolchainPrivate
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.collection.CollectRequest
import org.eclipse.aether.collection.DependencyCollectionException
import org.eclipse.aether.graph.Dependency
import org.eclipse.aether.graph.DependencyNode
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Writes `target/assayer/config.properties`, the settings the Assayer engine starts the test server
 * with, and adds `-Dassayer.config=<that file>` to the `argLine` property Surefire passes to the test
 * JVM. Downloads the Paper server and, unless [pluginJar] is set, packs `target/classes` into the
 * plugin jar to install, since Maven's `package` phase runs after `test`.
 */
@Mojo(name = "config", defaultPhase = LifecyclePhase.PROCESS_TEST_CLASSES, requiresDependencyResolution = ResolutionScope.TEST, threadSafe = true)
class ConfigMojo : AbstractMojo() {
    @Parameter(defaultValue = "\${project}", readonly = true, required = true)
    private lateinit var project: MavenProject

    @Parameter(defaultValue = "\${session}", readonly = true, required = true)
    private lateinit var session: MavenSession

    @Component
    private lateinit var repositorySystem: RepositorySystem

    @Component
    private lateinit var toolchainManager: ToolchainManager

    /**
     * Minecraft/Paper version, from 1.21 up to the newest version this Assayer release supports (the
     * default). The harness and paper-api dependencies must match it.
     */
    @Parameter(property = "assayer.paperVersion")
    private var paperVersion: String? = null

    /** Paper build number. Defaults to the build of [paperVersion] this Assayer release was tested with. */
    @Parameter(property = "assayer.paperBuild")
    private var paperBuild: Int? = null

    /**
     * You must accept the Minecraft EULA (https://aka.ms/MinecraftEULA) to run a server. Tests fail
     * with an explanation until this is true.
     */
    @Parameter(property = "assayer.acceptEula", defaultValue = "false")
    private var acceptEula: Boolean = false

    /**
     * The plugin under test. Defaults to a jar of `target/classes` that this goal builds. A jar from
     * the `package` phase (a shaded jar, for example) only exists when the specs run after `package`.
     */
    @Parameter(property = "assayer.pluginJar")
    private var pluginJar: File? = null

    /** Other plugin jars to install, e.g. dependencies like Vault or LuckPerms. */
    @Parameter
    private var extraPlugins: List<File> = emptyList()

    /** Entries merged into server.properties (on top of fast, test-friendly defaults). */
    @Parameter
    private var serverProperties: Map<String, String> = emptyMap()

    /**
     * Directories whose contents are copied into the server directory before every start. Later
     * directories win. Defaults to `src/test/server`.
     */
    @Parameter
    private var serverFiles: List<File>? = null

    /** A world folder copied as the main world. Defaults to `src/test/world` when that directory exists. */
    @Parameter(property = "assayer.worldTemplate")
    private var worldTemplate: File? = null

    /** Name of the main world (`level-name`). */
    @Parameter(defaultValue = "world")
    private var worldName: String = "world"

    /** JVM arguments for the server process. Defaults to `-Xms1G -Xmx2G`. */
    @Parameter
    private var jvmArgs: List<String>? = null

    /** Arguments passed to Paper after `--nogui`. */
    @Parameter
    private var serverArgs: List<String> = emptyList()

    /**
     * The `java` executable that runs the server. Defaults to a JDK from Maven's toolchains of the
     * Java version [paperVersion] runs on, or else the Java running Maven.
     */
    @Parameter(property = "assayer.java")
    private var java: File? = null

    @Parameter(defaultValue = "300")
    private var startupTimeoutSeconds: Long = 300

    @Parameter(defaultValue = "60")
    private var shutdownTimeoutSeconds: Long = 60

    /** Delete the world before every run so runs are reproducible. */
    @Parameter(property = "assayer.freshWorld", defaultValue = "true")
    private var freshWorld: Boolean = true

    /** Echo the server console into the build output. The log is always written to the server directory. */
    @Parameter(property = "assayer.showServerOutput", defaultValue = "false")
    private var showServerOutput: Boolean = false

    /** How many servers run specs at the same time. */
    @Parameter(defaultValue = "1")
    private var parallelServers: Int = 1

    /** While a test waits for ticks, run them back to back instead of 20 a second. */
    @Parameter(defaultValue = "false")
    private var fastForwardTicks: Boolean = false

    /**
     * Libraries your plugin provides at runtime that are neither in its jar nor in its `plugin.yml`
     * `libraries:` list, e.g. ones a PluginLoader adds. Tests then use the plugin's copy.
     */
    @Parameter
    private var providedByPlugin: List<File> = emptyList()

    @Parameter(property = "maven.test.skip", defaultValue = "false")
    private var mavenTestSkip: Boolean = false

    override fun execute() {
        // A parent pom, a module without tests or a build with -Dmaven.test.skip has nothing to run.
        // -DskipTests doesn't skip this goal: a pom can still have Failsafe run the specs.
        val testClasses = File(project.build.testOutputDirectory)
        if (mavenTestSkip || project.packaging == "pom" || !testClasses.walkTopDown().any { it.name.endsWith(".class") }) {
            log.info("No test classes; not writing the Assayer config")
            return
        }
        val build = BuildInfo.load()
        val version = paperVersion ?: build.paperVersion
        val release = build.releases[version] ?: throw MojoExecutionException(
            "Assayer ${build.version} does not support Paper $version. Supported versions: ${build.releases.keys.joinToString()}. " +
                "Set <paperVersion> in the assayer-maven-plugin configuration to one of them.",
        )
        val paperBuild = paperBuild ?: release.build
        val outDir = File(project.build.directory, "assayer")
        val cacheDir = File(System.getProperty("user.home"), ".m2/assayer")

        val paperJar = File(outDir, "paper-$version-$paperBuild.jar")
        try {
            downloadPaper(version, paperBuild, File(cacheDir, "paper/paper-$version-$paperBuild.jar"), paperJar, "Assayer-Maven-Plugin", log::info)
        } catch (e: Exception) {
            throw MojoExecutionException("Could not download Paper $version build $paperBuild: ${e.message}", e)
        }

        val plugin = pluginJar ?: packClasses(outDir)
        if (!plugin.isFile) {
            throw MojoExecutionException(
                "The plugin jar $plugin does not exist. A jar from the package phase needs this goal bound to a later " +
                    "phase (pre-integration-test, with the specs run by Failsafe), or leave <pluginJar> unset to install a jar of target/classes.",
            )
        }
        val (javaPath, javaVersion) = serverJava(version, release.java)
        // Surefire may run the tests on another JDK (a toolchain), so only the server's Java is known.
        javaVersion?.let { checkClassVersion(plugin, it, version) }

        val defaultServerFiles = File(project.basedir, "src/test/server")
        val config = File(outDir, "config.properties")
        HarnessConfigFile(
            java = javaPath,
            paperJar = paperJar,
            paperVersion = version,
            serverDir = File(outDir, "server").absolutePath,
            bundlerRepoDir = File(cacheDir, "bundler/$version").absolutePath,
            pluginJars = listOf(plugin) + extraPlugins,
            serverClasspath = serverClasspath(plugin),
            jvmArgs = jvmArgs ?: listOf("-Xms1G", "-Xmx2G"),
            serverArgs = serverArgs,
            serverFiles = (serverFiles ?: listOf(defaultServerFiles)).map { it.absolutePath },
            optionalServerFiles = listOf(defaultServerFiles.absolutePath),
            worldTemplate = (worldTemplate ?: File(project.basedir, "src/test/world").takeIf { it.isDirectory })?.absolutePath,
            worldName = worldName,
            serverProperties = serverProperties,
            startupTimeoutSeconds = startupTimeoutSeconds,
            shutdownTimeoutSeconds = shutdownTimeoutSeconds,
            freshWorld = freshWorld,
            showServerOutput = showServerOutput,
            eula = acceptEula,
            parallelServers = parallelServers,
            fastForwardTicks = fastForwardTicks,
        ).write(config)
        passToSurefire(config)
    }

    /** A jar of `target/classes`, the plugin as `package` would build it without shading. */
    private fun packClasses(outDir: File): File {
        val classes = File(project.build.outputDirectory)
        if (!classes.isDirectory) throw MojoExecutionException("No compiled plugin in $classes; run at least the compile phase")
        val jar = File(outDir, "${project.build.finalName}.jar")
        outDir.mkdirs()
        val tmp = File(outDir, "${jar.name}.${ProcessHandle.current().pid()}.tmp")
        try {
            JarOutputStream(tmp.outputStream().buffered()).use { out ->
                classes.walkTopDown().filter { it != classes }.sortedBy { it.relativeTo(classes).invariantSeparatorsPath }.forEach { f ->
                    val name = f.relativeTo(classes).invariantSeparatorsPath + if (f.isDirectory) "/" else ""
                    out.putNextEntry(JarEntry(name).apply { time = f.lastModified() })
                    if (f.isFile) f.inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            Files.move(tmp.toPath(), jar.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
        return jar
    }

    /** The server's `java` and its version, when known. */
    private fun serverJava(version: String, required: Int): Pair<String, Int?> {
        java?.let { return it.absolutePath to null }
        val toolchain = toolchainManager.getToolchains(session, "jdk", mapOf("version" to "[$required,${required + 1})")).firstOrNull()
        toolchain?.findTool("java")?.let { return it to required }
        // The JDK the build selected (maven-toolchains-plugin), if new enough; its exact version is unknown.
        val selected = toolchainManager.getToolchainFromBuildContext("jdk", session) as? ToolchainPrivate
        if (selected != null && selected.matchesRequirements(mapOf("version" to "[$required,)"))) {
            selected.findTool("java")?.let { return it to null }
        }
        val current = Runtime.version().feature()
        if (current < required) {
            throw MojoExecutionException(
                "Paper $version needs Java $required, but Maven runs on Java $current and no JDK $required is in " +
                    "~/.m2/toolchains.xml. Run Maven on Java $required or newer, add a JDK $required toolchain, or set <java>.",
            )
        }
        return File(System.getProperty("java.home"), "bin/java").absolutePath to current
    }

    /**
     * A plugin whose main class is built for a newer Java than the server runs on fails to load with
     * an UnsupportedClassVersionError deep in the server log; say what to change instead.
     */
    private fun checkClassVersion(plugin: File, runtime: Int, version: String) {
        val compiled = classFileJava(plugin) ?: return
        if (compiled > runtime) {
            throw MojoExecutionException(
                "The plugin's main class is built for Java $compiled, but Paper $version runs on Java $runtime. " +
                    "Compile for Java $runtime (<maven.compiler.release>$runtime</maven.compiler.release>), or set <java>.",
            )
        }
    }

    /**
     * Test classes, resources and test-only libraries: the server gets everything else from the plugin
     * (its jar and `plugin.yml` `libraries:`), Paper (paper-api and its dependencies, and any other
     * `provided` dependency) or another installed plugin.
     */
    private fun serverClasspath(plugin: File): List<File> {
        val byFile = project.artifacts.filter { it.file != null }.associateBy { it.file.canonicalFile }
        val paperApi = project.artifacts.firstOrNull { it.groupId == "io.papermc.paper" && it.artifactId == "paper-api" }
        val fromServer = closure(listOfNotNull(paperApi?.let { "${it.groupId}:${it.artifactId}:${it.version}" }))
        // With `provided` paper-api and libraries, as usual, their dependencies are `provided` too; the
        // closures matter when one of them, or something it depends on, is also a test dependency.
        val fromPlugin = closure(descriptorLibraries(plugin))
        val excluded = (extraPlugins + providedByPlugin + plugin).map { it.canonicalFile }.toSet()
        val main = File(project.build.outputDirectory).canonicalFile
        return project.testClasspathElements.map(::File).filter { f ->
            val file = f.canonicalFile
            val artifact = byFile[file]
            // Classifier included: a `tests` jar next to the plain one Paper loads is the tests' own.
            val module = artifact?.let { Module(it.groupId, it.artifactId, it.classifier.orEmpty()) }
            file.exists() && file != main && file !in excluded &&
                (artifact == null || artifact.scope == Artifact.SCOPE_TEST) &&
                module !in fromServer && module !in fromPlugin &&
                TEST_JVM_ONLY.none { f.name.startsWith(it) }
        }
    }

    private data class Module(val group: String, val name: String, val classifier: String)

    /** [coordinates] and everything they depend on at runtime, as Paper's library loader resolves them. */
    private fun closure(coordinates: List<String>): Set<Module> {
        if (coordinates.isEmpty()) return emptySet()
        val request = CollectRequest()
        request.repositories = project.remoteProjectRepositories
        val modules = HashSet<Module>()
        for (c in coordinates) {
            val artifact = try {
                DefaultArtifact(c)
            } catch (e: IllegalArgumentException) {
                log.warn("Ignoring library '$c': ${e.message}")
                continue
            }
            // Listed modules count even when resolving their dependencies fails.
            modules.add(Module(artifact.groupId, artifact.artifactId, artifact.classifier))
            request.addDependency(Dependency(artifact, "runtime"))
        }
        val root = try {
            repositorySystem.collectDependencies(session.repositorySession, request).root
        } catch (e: DependencyCollectionException) {
            log.warn("Could not resolve every dependency of $coordinates; the test classpath may contain a second copy of some: ${e.message}")
            e.result.root
        }
        fun visit(node: DependencyNode) {
            node.artifact?.let { modules.add(Module(it.groupId, it.artifactId, it.classifier)) }
            node.children.forEach(::visit)
        }
        root?.children?.forEach(::visit)
        return modules
    }

    /** Appends `-Dassayer.config` to `argLine`, which Surefire and Failsafe pass to the test JVM, like JaCoCo's agent. */
    private fun passToSurefire(config: File) {
        val arg = "-Dassayer.config=${config.absolutePath}"
        val quoted = if (arg.any { it.isWhitespace() }) "\"$arg\"" else arg
        val existing = project.properties.getProperty("argLine")?.takeIf { it.isNotBlank() }
        project.properties.setProperty("argLine", listOfNotNull(existing, quoted).joinToString(" "))
        log.info("Wrote the Assayer config to $config")
    }
}
