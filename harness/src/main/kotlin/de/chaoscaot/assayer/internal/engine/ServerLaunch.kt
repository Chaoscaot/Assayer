package de.chaoscaot.assayer.internal.engine

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

/**
 * Builds the command line of the server JVMs.
 *
 * Paperclip extracts Paper and its libraries into the bundler cache and then loads them through
 * its own class loader. Once they are extracted, the server starts straight from those jars on the
 * class path instead. Paper runs the same way, and the JVM can then map a class data sharing (CDS)
 * archive of the classes Paper loads, which takes a few seconds off every start. The first run
 * with a new JDK, Paper build or `jvmArgs` records the archive when server 1 exits.
 */
internal class ServerLaunch private constructor(
    private val config: HarnessConfig,
    /** Paper and its libraries, or null to start through Paperclip. */
    private val classpath: List<File>?,
    private val mainClass: String?,
    /** An archive recorded by an earlier run. */
    private val archive: File?,
    /** Where server 1 records a new archive, moved to [Recording.target] once the server exits cleanly. */
    private val recording: Recording?,
) {
    private class Recording(val tmp: File, val target: File, val failed: File)

    /** The JVM writes the archive as it exits, so server 1 gets longer to stop while recording. */
    fun shutdownTimeoutSeconds(index: Int): Long =
        config.shutdownTimeoutSeconds + if (recording != null && index == 0) RECORDING_SECONDS else 0

    fun command(index: Int, port: Int, serverDir: File): List<String> = buildList {
        add(config.java.absolutePath)
        addAll(config.jvmArgs)
        if (archive != null) add("-XX:SharedArchiveFile=${archive.absolutePath}")
        if (recording != null && index == 0) add("-XX:ArchiveClassesAtExit=${recording.tmp.absolutePath}")
        add("-Dassayer.port=$port")
        config.bundlerRepoDir?.let { add("-DbundlerRepoDir=${it.absolutePath}") }
        add("-Dpaper.disableStartupVersionCheck=true")
        // A world template from before 26.1 is migrated on every run; skip Paper's 30 s warning delay.
        add("-Dpaper.disableMigrationDelay=true")
        add("-Dnet.kyori.ansi.colorLevel=none")
        add("-Dterminal.jline=false")
        add("-Dterminal.ansi=false")
        if (classpath != null && mainClass != null) {
            add("-cp")
            add(classpath.joinToString(File.pathSeparator) { it.absolutePath })
            add(mainClass)
        } else {
            add("-jar")
            add(config.paperJar.absolutePath)
        }
        add("--nogui")
        // Pin the world to the server directory, where it was reset and seeded; bukkit.yml could move it.
        add("--world-container")
        add(serverDir.absolutePath)
        addAll(config.serverArgs)
    }

    /**
     * Called once the process of server [index] has ended. Keeps a recorded archive after a clean
     * exit. After a failed recording it leaves a marker, so later runs don't pay for recording
     * again until the JDK, Paper build or `jvmArgs` change.
     */
    fun exited(index: Int, exitCode: Int) {
        val r = recording?.takeIf { index == 0 } ?: return
        if (exitCode != 0 || r.tmp.length() == 0L) {
            r.tmp.delete()
            // A test run that crashed says nothing about recording; only a clean exit without an archive does.
            if (exitCode == 0) r.failed.createNewFile()
            return
        }
        try {
            Files.move(r.tmp.toPath(), r.target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(r.tmp.toPath(), r.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            r.tmp.delete()
        }
    }

    companion object {
        fun prepare(config: HarnessConfig): ServerLaunch {
            val (classpath, mainClass) = runCatching { extractedPaper(config) }.getOrNull()
                ?: return ServerLaunch(config, null, null, null, null)
            val target = archiveFile(config, classpath)
            val failed = target?.let { File(it.path + ".failed") }
            return when {
                target == null || failed!!.exists() -> ServerLaunch(config, classpath, mainClass, null, null)
                target.isFile -> ServerLaunch(config, classpath, mainClass, target, null)
                !supportsDynamicArchive(config) -> ServerLaunch(config, classpath, mainClass, null, null)
                else -> {
                    target.parentFile.mkdirs()
                    val tmp = File(target.parentFile, "${target.name}.${ProcessHandle.current().pid()}.tmp")
                    ServerLaunch(config, classpath, mainClass, null, Recording(tmp, target, failed))
                }
            }
        }

        /**
         * Paper's jars in Paperclip's order (versions, then libraries), extracting them with
         * Paperclip's patch-only mode first when needed. Null when there is no bundler cache or
         * extraction failed; the server then starts through Paperclip as before.
         */
        private fun extractedPaper(config: HarnessConfig): Pair<List<File>, String>? {
            val repo = config.bundlerRepoDir ?: return null
            val (files, mainClass) = JarFile(config.paperJar).use { jar ->
                fun text(name: String) = jar.getEntry(name)?.let { e -> jar.getInputStream(e).use { String(it.readBytes()) } }
                fun list(kind: String) = text("META-INF/$kind.list").orEmpty().lines().filter { it.isNotBlank() }
                    .map { File(repo, "$kind/${it.split('\t')[2]}") }
                (list("versions") + list("libraries")) to (text("META-INF/main-class")?.trim() ?: return null)
            }
            if (files.isEmpty()) return null
            // Written after a complete extraction, so a half-written jar from an interrupted run is never used.
            val marker = File(repo, ".assayer-extracted-${config.paperJar.name}")
            fun ready() = marker.isFile && files.all { it.isFile }
            if (ready()) return files to mainClass
            repo.mkdirs()
            FileChannel.open(File(repo, ".assayer.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    if (!ready()) {
                        marker.delete()
                        val process = ProcessBuilder(
                            config.java.absolutePath, "-Dpaperclip.patchonly=true", "-DbundlerRepoDir=${repo.absolutePath}",
                            "-jar", config.paperJar.absolutePath,
                        ).directory(repo).redirectErrorStream(true).redirectOutput(File(repo, "assayer-extract.log")).start()
                        if (!process.waitFor(config.startupTimeoutSeconds, TimeUnit.SECONDS)) {
                            process.destroyForcibly()
                            return null
                        }
                        if (process.exitValue() != 0 || !files.all { it.isFile }) return null
                        marker.createNewFile()
                    }
                }
            }
            return files to mainClass
        }

        /** Whether the server JVM knows `-XX:ArchiveClassesAtExit` (HotSpot). */
        private fun supportsDynamicArchive(config: HarnessConfig): Boolean = runCatching {
            val p = ProcessBuilder(config.java.absolutePath, "-XX:+PrintFlagsFinal", "-version").redirectErrorStream(true).start()
            val flags = p.inputStream.bufferedReader().readText()
            p.waitFor(30, TimeUnit.SECONDS) && Regex("\\sArchiveClassesAtExit\\s").containsMatchIn(flags)
        }.getOrDefault(false)

        /**
         * The archive for this JDK, class path and `jvmArgs`. The JVM refuses an archive that does
         * not match them, so the name changes with each of them. Null when `jvmArgs` configure
         * class data sharing themselves, e.g. `-Xshare:off` to turn it off.
         */
        private fun archiveFile(config: HarnessConfig, classpath: List<File>): File? {
            val repo = config.bundlerRepoDir ?: return null
            if (config.jvmArgs.any { arg -> CDS_FLAGS.any { it in arg } }) return null
            val java = config.java.canonicalFile
            val javaHome = java.parentFile.parentFile
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(value: String) = digest.update("$value\n".toByteArray())
            add(java.path)
            File(javaHome, "release").takeIf { it.isFile }?.let { add(it.readText()) }
            File(javaHome, "lib/modules").let { add("${it.length()}:${it.lastModified()}") }
            config.jvmArgs.forEach(::add)
            classpath.forEach { add("${it.absolutePath}:${it.length()}:${it.lastModified()}") }
            val key = digest.digest().take(8).joinToString("") { "%02x".format(it) }
            return File(repo, "cds/paper-$key.jsa")
        }

        private const val RECORDING_SECONDS = 300L
        private val CDS_FLAGS = listOf("-Xshare", "SharedArchiveFile", "ArchiveClassesAtExit", "AutoCreateSharedArchive", "AOTCache", "AOTMode", "AOTConfiguration")
    }
}
