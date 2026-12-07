package de.chaoscaot.assayer.gradle

import de.chaoscaot.assayer.common.downloadPaper
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Downloads a Paper build from PaperMC's Fill API into the shared Gradle cache, verifies its checksum
 * and links it into the project. Each project has its own output so several projects of one build
 * can run Assayer without declaring the same file.
 */
@DisableCachingByDefault(because = "Downloads into the Gradle user home; already shared between projects")
abstract class DownloadPaper : DefaultTask() {
    @get:Input abstract val paperVersion: Property<String>
    @get:Input abstract val paperBuild: Property<Int>
    /** The download shared by all projects. */
    @get:Internal abstract val cacheFile: RegularFileProperty
    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun download() = downloadPaper(
        paperVersion.get(), paperBuild.get(), cacheFile.get().asFile, outputFile.get().asFile, "Assayer-Gradle-Plugin", logger::lifecycle,
    )
}
