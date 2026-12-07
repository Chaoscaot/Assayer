package de.chaoscaot.assayer.gradle

import de.chaoscaot.assayer.common.HarnessConfigFile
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
        val pluginLibraries = pluginLibraryComponents(descriptorJar.get().asFile, testRuntimeGraph.get())
        val pluginLibraryFiles = testRuntimeArtifacts.get().filter { it.first in pluginLibraries }.map { it.second }.toSet()
        HarnessConfigFile(
            java = java.get(),
            paperJar = paperJar.get().asFile,
            paperVersion = paperVersion.get(),
            serverDir = serverDir.get(),
            bundlerRepoDir = bundlerRepoDir.get(),
            pluginJars = pluginJars.files.toList(),
            serverClasspath = serverClasspath.files.filter { it.exists() && it !in pluginLibraryFiles },
            jvmArgs = jvmArgs.get(),
            serverArgs = serverArgs.get(),
            serverFiles = serverFiles.get(),
            optionalServerFiles = optionalServerFiles.get(),
            worldTemplate = worldTemplate.orNull,
            worldName = worldName.get(),
            serverProperties = serverProperties.get(),
            startupTimeoutSeconds = startupTimeoutSeconds.get(),
            shutdownTimeoutSeconds = shutdownTimeoutSeconds.get(),
            freshWorld = freshWorld.get(),
            showServerOutput = showServerOutput.get(),
            eula = eula.get(),
            parallelServers = parallelServers.get(),
            fastForwardTicks = fastForwardTicks.get(),
        ).write(outputFile.get().asFile)
    }
}
