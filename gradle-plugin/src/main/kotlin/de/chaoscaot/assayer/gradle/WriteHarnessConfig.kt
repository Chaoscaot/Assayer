package de.chaoscaot.assayer.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.io.StringWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** Writes the properties file the JUnit engine reads (see HarnessConfig in the harness module). */
@org.gradle.work.DisableCachingByDefault(because = "Writes absolute paths and is trivial to regenerate")
abstract class WriteHarnessConfig : DefaultTask() {
    @get:Input abstract val java: Property<String>
    @get:InputFile @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val paperJar: RegularFileProperty
    @get:Input abstract val paperVersion: Property<String>
    @get:Input abstract val serverDir: Property<String>
    @get:Input abstract val bundlerRepoDir: Property<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) abstract val pluginJars: ConfigurableFileCollection
    @get:Classpath abstract val serverClasspath: ConfigurableFileCollection
    /** The plugin under test, whose plugin.yml `libraries:` are removed from [serverClasspath]. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val descriptorJar: RegularFileProperty
    @get:Input abstract val testRuntimeGraph: Property<ResolvedComponentResult>
    @get:Internal abstract val testRuntimeArtifacts: ListProperty<Pair<ComponentIdentifier, File>>
    @get:Input abstract val jvmArgs: ListProperty<String>
    @get:Input abstract val serverArgs: ListProperty<String>
    /** Ordered root paths: later roots win. The test task tracks their contents. */
    @get:Input abstract val serverFiles: ListProperty<String>
    /** Roots that may be missing: the default src/test/server. */
    @get:Input abstract val optionalServerFiles: ListProperty<String>
    @get:Input @get:Optional abstract val worldTemplate: Property<String>
    @get:Input abstract val worldName: Property<String>
    @get:Input abstract val serverProperties: MapProperty<String, String>
    @get:Input abstract val startupTimeoutSeconds: Property<Long>
    @get:Input abstract val shutdownTimeoutSeconds: Property<Long>
    @get:Input abstract val freshWorld: Property<Boolean>
    @get:Input abstract val showServerOutput: Property<Boolean>
    @get:Input abstract val eula: Property<Boolean>
    @get:Input abstract val parallelServers: Property<Int>
    @get:Input abstract val fastForwardTicks: Property<Boolean>
    @get:OutputFile abstract val outputFile: RegularFileProperty

    init {
        // Inputs normalise away absolute paths and dependency-graph details that the output depends
        // on; rewriting the file is cheap, and the test task only reruns when its content changes.
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun write() {
        val p = Properties()
        p["java"] = java.get()
        p["paperJar"] = paperJar.get().asFile.absolutePath
        p["paperVersion"] = paperVersion.get()
        p["serverDir"] = serverDir.get()
        p["bundlerRepoDir"] = bundlerRepoDir.get()
        p["pluginJars"] = pluginJars.files.joinToString(File.pathSeparator) { it.absolutePath }
        val pluginLibraries = pluginLibraryComponents(descriptorJar.get().asFile, testRuntimeGraph.get())
        val pluginLibraryFiles = testRuntimeArtifacts.get().filter { it.first in pluginLibraries }.map { it.second }.toSet()
        p["serverClasspath"] = serverClasspath.files.filter { it.exists() && it !in pluginLibraryFiles }.joinToString(File.pathSeparator) { it.absolutePath }
        p["jvmArgs"] = jvmArgs.get().joinToString("\n")
        p["serverArgs"] = serverArgs.get().joinToString("\n")
        // All configured roots, existing or not: the engine checks them when the server starts, so a
        // directory created later is picked up without this task rerunning.
        p["serverFiles"] = serverFiles.get().joinToString(File.pathSeparator)
        p["optionalServerFiles"] = optionalServerFiles.get().joinToString(File.pathSeparator)
        worldTemplate.orNull?.let { p["worldTemplate"] = it }
        p["worldName"] = worldName.get()
        serverProperties.get().forEach { (k, v) -> p["server.$k"] = v }
        p["startupTimeoutSeconds"] = startupTimeoutSeconds.get().toString()
        p["shutdownTimeoutSeconds"] = shutdownTimeoutSeconds.get().toString()
        p["freshWorld"] = freshWorld.get().toString()
        p["showServerOutput"] = showServerOutput.get().toString()
        p["eula"] = eula.get().toString()
        p["parallelServers"] = parallelServers.get().toString()
        p["fastForwardTicks"] = fastForwardTicks.get().toString()
        // Without the timestamp Properties.store adds, so an unchanged config leaves the test task up to date.
        val text = StringWriter().also { p.store(it, "Generated by Assayer") }.toString()
            .lines().filterIndexed { i, line -> i != 1 || !line.startsWith("#") }.joinToString("\n")
        // Replaced whole: a test run of another Gradle invocation may be reading it right now.
        val target = outputFile.get().asFile.apply { parentFile.mkdirs() }
        val tmp = File(target.parentFile, "${target.name}.${ProcessHandle.current().pid()}.tmp").apply { writeText(text) }
        // Windows refuses to replace a file for the moment another process (a reader, a virus
        // scanner) has it open, so retry briefly.
        try {
            for (attempt in 1..20) {
                try {
                    try {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    return
                } catch (e: java.nio.file.FileSystemException) {
                    if (attempt == 20 || e is java.nio.file.NoSuchFileException) throw e
                    Thread.sleep(50)
                }
            }
        } finally {
            tmp.delete()
        }
    }
}
