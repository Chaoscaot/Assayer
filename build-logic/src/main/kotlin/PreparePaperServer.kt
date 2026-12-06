import io.sigpipe.jbsdiff.Patch
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Produces a compile-time copy of the Paper server (patched, Mojang-named classes) plus all of its
 * libraries, without executing the server. Mirrors what Paperclip does on first launch:
 * download Mojang's server bundle, extract the inner server jar and apply Paper's bsdiff patch.
 */
abstract class PreparePaperServer : DefaultTask() {
    @get:Input abstract val paperVersion: Property<String>
    @get:Input abstract val paperBuild: Property<Int>
    @get:Input abstract val paperclipSha256: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val work = File(temporaryDir, "work").apply { deleteRecursively(); mkdirs() }
        val version = paperVersion.get()
        val paperclip = File(work, "paperclip.jar")
        download(
            "https://fill-data.papermc.io/v1/objects/${paperclipSha256.get()}/paper-$version-${paperBuild.get()}.jar",
            paperclip, paperclipSha256.get(),
        )
        ZipFile(paperclip).use { zip ->
            // META-INF/download-context: <sha256>\t<url>\t<name>
            val (mojangSha, mojangUrl) = zip.text("META-INF/download-context").trim().split('\t')
            val mojang = File(work, "mojang.jar")
            download(mojangUrl, mojang, mojangSha)
            val libs = File(out, "libraries").apply { mkdirs() }
            ZipFile(mojang).use { mz ->
                mz.extractLibraries(libs)
                zip.text("META-INF/patches.list").lines().filter { it.isNotBlank() }.forEach { line ->
                    // <location>\t<original sha>\t<patch sha>\t<output sha>\t<original>\t<patch>\t<output>, where
                    // location is `versions` (the server) or `libraries` (a patched library, before 26.1).
                    val p = line.split('\t')
                    val location = p[0]
                    val (originalSha, patchSha, outputSha, originalPath, patchPath, outputPath) = p.drop(1)
                    val original = mz.bytes("META-INF/$location/$originalPath").also { check(sha(it) == originalSha) }
                    val patch = zip.bytes("META-INF/$location/$patchPath").also { check(sha(it) == patchSha) }
                    val target = File(if (location == "libraries") libs else out, File(outputPath).name)
                    if (location == "libraries") File(libs, File(originalPath).name).delete()
                    target.outputStream().use { Patch.patch(original, patch, it) }
                    check(sha(target.readBytes()) == outputSha) { "Patched jar checksum mismatch" }
                }
            }
            zip.extractLibraries(libs)
        }
        work.deleteRecursively()
    }

    private operator fun <T> List<T>.component6() = this[5]
    private fun ZipFile.text(name: String) = String(bytes(name))
    private fun ZipFile.bytes(name: String) = getInputStream(getEntry(name) ?: error("$name missing")).use { it.readBytes() }
    private fun ZipFile.extractLibraries(into: File) = entries().asSequence()
        .filter { it.name.startsWith("META-INF/libraries/") && it.name.endsWith(".jar") }
        .forEach { e -> File(into, e.name.substringAfterLast('/')).outputStream().use { o -> getInputStream(e).use { it.copyTo(o) } } }

    private fun download(url: String, to: File, expectedSha: String) {
        logger.lifecycle("Downloading $url")
        URI(url).toURL().openStream().use { input -> to.outputStream().use { input.copyTo(it) } }
        check(sha(to.readBytes()) == expectedSha) { "Checksum mismatch for $url" }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
