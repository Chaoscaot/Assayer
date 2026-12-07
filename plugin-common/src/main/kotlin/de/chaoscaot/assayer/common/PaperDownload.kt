package de.chaoscaot.assayer.common

import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Downloads Paper [version] build [build] from PaperMC's Fill API into [cached] unless it is already
 * there, verifies its checksum and links it to [output]. [log] reports a download.
 */
internal fun downloadPaper(version: String, build: Int, cached: File, output: File, userAgent: String, log: (String) -> Unit) {
    if (!cached.isFile) downloadTo(version, build, cached, userAgent, log)
    val target = output.toPath()
    Files.createDirectories(target.parent)
    Files.deleteIfExists(target)
    try {
        Files.createLink(target, cached.toPath())
    } catch (_: Exception) {
        Files.copy(cached.toPath(), target)
    }
}

private fun downloadTo(version: String, build: Int, target: File, userAgent: String, log: (String) -> Unit) {
    val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
    fun request(url: String) = HttpRequest.newBuilder(URI(url)).header("User-Agent", userAgent).build()
    val api = "https://fill.papermc.io/v3/projects/paper/versions/$version/builds/$build"
    val json = client.send(request(api), HttpResponse.BodyHandlers.ofString()).also {
        check(it.statusCode() == 200) { "Paper $version build $build not found (${it.statusCode()}): ${it.body()}" }
    }.body()
    val server = json.substringAfter("\"server:default\"")
    val url = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").find(server)?.groupValues?.get(1) ?: error("No download URL in $api")
    val sha256 = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]+)\"").find(server)?.groupValues?.get(1) ?: error("No checksum in $api")

    log("Downloading Paper $version build $build")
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
