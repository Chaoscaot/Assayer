package de.chaoscaot.assayer.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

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

    init {
        outputs.upToDateWhen { outputFile.get().asFile.isFile }
    }

    @TaskAction
    fun download() {
        val cached = cacheFile.get().asFile
        if (!cached.isFile) downloadTo(cached)
        val output = outputFile.get().asFile.toPath()
        Files.createDirectories(output.parent)
        Files.deleteIfExists(output)
        try {
            Files.createLink(output, cached.toPath())
        } catch (_: Exception) {
            Files.copy(cached.toPath(), output)
        }
    }

    private fun downloadTo(target: java.io.File) {
        val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
        val api = "https://fill.papermc.io/v3/projects/paper/versions/${paperVersion.get()}/builds/${paperBuild.get()}"
        val json = client.send(request(api), HttpResponse.BodyHandlers.ofString()).also {
            check(it.statusCode() == 200) { "Paper ${paperVersion.get()} build ${paperBuild.get()} not found (${it.statusCode()}): ${it.body()}" }
        }.body()
        val server = json.substringAfter("\"server:default\"")
        val url = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").find(server)?.groupValues?.get(1) ?: error("No download URL in $api")
        val sha256 = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]+)\"").find(server)?.groupValues?.get(1) ?: error("No checksum in $api")

        logger.lifecycle("Downloading Paper ${paperVersion.get()} build ${paperBuild.get()}")
        target.parentFile.mkdirs()
        val tmp = Files.createTempFile(target.parentFile.toPath(), target.name, ".part")
        try {
            client.send(request(url), HttpResponse.BodyHandlers.ofFile(tmp))
            val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(tmp)).joinToString("") { "%02x".format(it) }
            check(digest == sha256) { "Checksum mismatch for $url: expected $sha256, got $digest" }
            Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun request(url: String) = HttpRequest.newBuilder(URI(url)).header("User-Agent", "Assayer-Gradle-Plugin").build()
}
