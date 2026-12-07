package de.chaoscaot.assayer.internal.client

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.nio.channels.FileLock
import java.util.concurrent.CancellationException
import java.util.concurrent.locks.ReentrantLock

/**
 * The files of one vanilla client version, downloaded from Mojang into Assayer's cache like the
 * launcher would: the client jar, its libraries (with the natives for this OS) and the assets.
 * Sounds and languages other than en_us are left out; a test client plays no sound.
 */
internal class ClientInstall private constructor(
    val version: String,
    val classpath: List<File>,
    val assetsDir: File,
    val assetIndex: String,
) {
    companion object {
        private const val MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private const val RESOURCES = "https://resources.download.minecraft.net"

        /** Within this JVM; a JVM holds the cache's file lock only once. */
        private val jvmLock = ReentrantLock()

        /**
         * Installs [version] into [cache] unless an earlier run did. Holds a file lock while it
         * downloads, for other test JVMs. Stops with a [CancellationException] once [active]
         * turns false, e.g. because the test that waits for it timed out.
         */
        fun install(cache: File, version: String, active: () -> Boolean): ClientInstall {
            cache.mkdirs()
            awaitLock(active) { jvmLock.tryLock() }
            try {
                FileChannel.open(File(cache, ".assayer.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                    var lock: FileLock? = null
                    awaitLock(active) { channel.tryLock().also { lock = it } != null }
                    lock!!.use { return Installer(cache, active).install(version) }
                }
            } finally {
                jvmLock.unlock()
            }
        }

        private fun awaitLock(active: () -> Boolean, tryAcquire: () -> Boolean) {
            while (!tryAcquire()) {
                if (!active()) throw CancellationException("Real client install was cancelled")
                Thread.sleep(250)
            }
        }
    }

    private class Installer(private val cache: File, private val active: () -> Boolean) {
        fun install(version: String): ClientInstall {
            val versionDir = File(cache, "versions/$version")
            val details = File(versionDir, "$version.json")
            if (!details.isFile) {
                val manifest = JsonParser.parseString(text(MANIFEST)).asJsonObject
                val entry = manifest.getAsJsonArray("versions").map { it.asJsonObject }.firstOrNull { it["id"].asString == version }
                    ?: error("Minecraft $version is not in Mojang's version manifest")
                download(entry["url"].asString, details, entry["sha1"].asString)
            }
            val json = JsonParser.parseString(details.readText()).asJsonObject
            val classpath = mutableListOf<File>()
            for (library in json.getAsJsonArray("libraries").map { it.asJsonObject }) {
                if (!allowed(library)) continue
                val artifact = library.getAsJsonObject("downloads")?.getAsJsonObject("artifact") ?: continue
                classpath += fetch(artifact, File(cache, "libraries/${artifact["path"].asString}"))
            }
            classpath += fetch(json.getAsJsonObject("downloads").getAsJsonObject("client"), File(versionDir, "client.jar"))
            val assets = File(cache, "assets")
            val index = json.getAsJsonObject("assetIndex")
            val indexFile = fetch(index, File(assets, "indexes/${index["id"].asString}.json"))
            val objects = JsonParser.parseString(indexFile.readText()).asJsonObject.getAsJsonObject("objects")
            for ((name, value) in objects.entrySet()) {
                if (!needed(name)) continue
                val hash = value.asJsonObject["hash"].asString
                val target = File(assets, "objects/${hash.take(2)}/$hash")
                if (!target.isFile) download("$RESOURCES/${hash.take(2)}/$hash", target, hash)
            }
            return ClientInstall(version, classpath, assets, index["id"].asString)
        }

        /** Assets a test client uses: textures, models, fonts and the like, but no sounds or other languages. */
        private fun needed(name: String): Boolean =
            !name.startsWith("minecraft/sounds/") && !name.startsWith("realms/") && !name.startsWith("icons/snapshot/") &&
                !(name.startsWith("minecraft/lang/") && name != "minecraft/lang/en_us.json")

        /** Evaluates a library's OS rules like the launcher does. */
        private fun allowed(library: JsonObject): Boolean {
            val rules = library.getAsJsonArray("rules") ?: return true
            var allowed = false
            for (rule in rules.map { it.asJsonObject }) {
                val os = rule.getAsJsonObject("os")?.get("name")?.asString
                if (os == null || os == currentOs) allowed = rule["action"].asString == "allow"
            }
            return allowed
        }

        private val currentOs: String = System.getProperty("os.name").lowercase().let {
            when {
                it.contains("win") -> "windows"
                it.contains("mac") -> "osx"
                else -> "linux"
            }
        }

        private fun fetch(download: JsonObject, target: File): File {
            if (!target.isFile) download(download["url"].asString, target, download["sha1"].asString)
            return target
        }

        private fun text(url: String): String = ByteArrayOutputStream().also { copy(url, it) }.toString(Charsets.UTF_8)

        /** Copies [url] into [output], checking between chunks whether the install was cancelled. */
        private fun copy(url: String, output: OutputStream) {
            checkActive()
            open(url).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }

        private fun checkActive() {
            if (!active()) throw CancellationException("Real client install was cancelled")
        }

        /** A stalled download fails instead of holding the cache lock forever. */
        private fun open(url: String) = URI(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }.getInputStream()

        private fun download(url: String, target: File, sha1: String) {
            target.parentFile.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.${ProcessHandle.current().pid()}.tmp")
            try {
                tmp.outputStream().use { copy(url, it) }
                val actual = MessageDigest.getInstance("SHA-1").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
                check(actual == sha1) { "Checksum mismatch for $url" }
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        }
    }
}
