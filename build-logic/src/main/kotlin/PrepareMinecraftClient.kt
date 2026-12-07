import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.net.URI
import java.security.MessageDigest

/**
 * Downloads the vanilla Minecraft client of [minecraftVersion] and the Java libraries it needs,
 * so the client agent can compile against them. From 26.1 on the client ships unobfuscated, with
 * Mojang's names. Natives are left out; nothing runs here.
 */
abstract class PrepareMinecraftClient : DefaultTask() {
    @get:Input abstract val minecraftVersion: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val version = minecraftVersion.get()
        @Suppress("UNCHECKED_CAST")
        val manifest = json(MANIFEST) as Map<String, Any?>
        val entry = (manifest["versions"] as List<Map<String, Any?>>).firstOrNull { it["id"] == version }
            ?: error("Minecraft $version is not in Mojang's version manifest")
        @Suppress("UNCHECKED_CAST")
        val details = json(entry["url"] as String) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val client = (details["downloads"] as Map<String, Map<String, Any?>>)["client"]!!
        download(client["url"] as String, File(out, "client-$version.jar"), client["sha1"] as String)
        @Suppress("UNCHECKED_CAST")
        for (library in details["libraries"] as List<Map<String, Any?>>) {
            val name = library["name"] as String
            // Natives (classifier natives-*) and platform-only jars hold no classes to compile against.
            if (name.split(':').size > 3 || library["rules"] != null) continue
            @Suppress("UNCHECKED_CAST")
            val artifact = (library["downloads"] as Map<String, Map<String, Any?>>)["artifact"] ?: continue
            val path = artifact["path"] as String
            download(artifact["url"] as String, File(out, "libraries/${path.substringAfterLast('/')}"), artifact["sha1"] as String)
        }
    }

    private fun json(url: String): Any = URI(url).toURL().openStream().use { JsonSlurper().parse(it) }

    private fun download(url: String, to: File, expectedSha1: String) {
        logger.info("Downloading $url")
        to.parentFile.mkdirs()
        URI(url).toURL().openStream().use { input -> to.outputStream().use { input.copyTo(it) } }
        val sha1 = MessageDigest.getInstance("SHA-1").digest(to.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha1 == expectedSha1) { "Checksum mismatch for $url" }
    }

    private companion object {
        const val MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    }
}
