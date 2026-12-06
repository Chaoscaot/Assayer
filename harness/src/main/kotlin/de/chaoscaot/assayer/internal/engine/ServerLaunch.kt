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
 * class path instead, in the order Paperclip would use, so Paper runs on the system class loader.
 * The JVM can then map a class data sharing (CDS) archive of the classes Paper loads, which takes a
 * few seconds off every start. The first local run with a new JDK, Paper build or `jvmArgs`
 * records the archive when server 1 exits. CI runs (the `CI` environment variable is set) and runs
 * with a Java agent or debugger don't record, since they rarely keep the cache or can't write it.
 */
internal class ServerLaunch private constructor(
    private val config: HarnessConfig,
    /** Paper and its libraries, or null to start through Paperclip. */
    private val paper: ExtractedPaper?,
    /** An archive recorded by an earlier run. */
    private val archive: File?,
    /** Where server 1 records a new archive, moved to [Recording.target] once the server exits cleanly. */
    private val recording: Recording?,
) {
    /**
     * Whether servers may start at the same time. Paperclip, the fallback, extracts into the
     * shared bundler cache on every start, and several at once would write over each other.
     */
    val parallelSafe: Boolean get() = paper != null || config.bundlerRepoDir == null

    /**
     * Runs [start], which starts a server and waits until it connects. Paperclip writes into the
     * shared bundler cache as it starts, so servers of other test JVMs started through it wait.
     */
    fun <T> starting(start: () -> T): T {
        val repo = config.bundlerRepoDir
        if (paper != null || repo == null) return start()
        // A cache without locks or read-only: start anyway, as a single test JVM always could.
        val channel = runCatching {
            repo.mkdirs()
            FileChannel.open(File(repo, ".assayer.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        }.getOrNull() ?: return start()
        channel.use {
            try {
                it.lock()
            } catch (_: java.io.IOException) {
            }
            return start()
        }
    }

    /** Whether [exited] already handled the recording process. */
    @Volatile private var recorded = false

    private class ExtractedPaper(val classpath: List<File>, val mainClass: String, val nativeAccess: String?)
    private class Recording(val tmp: File, val target: File, val failed: File)

    /** The JVM writes the archive as it exits, so server 1 gets longer to stop while recording. */
    fun shutdownTimeoutSeconds(index: Int, recording: Boolean = true): Long =
        config.shutdownTimeoutSeconds + if (recording && this.recording != null && index == 0) RECORDING_SECONDS else 0

    /** The server JVM's feature version, from its `release` file; 0 if unknown. */
    private val javaFeatureVersion: Int by lazy {
        val release = File(config.java.canonicalFile.parentFile.parentFile, "release").takeIf { it.isFile }?.readText().orEmpty()
        Regex("JAVA_VERSION=\"(\\d+)").find(release)?.groupValues?.get(1)?.toInt() ?: 0
    }

    /** [record] is false for a server started again by `restartServer()`; its first process already recorded. */
    fun command(index: Int, port: Int, serverDir: File, record: Boolean = true): List<String> = buildList {
        add(config.java.absolutePath)
        // First, so it stays within the part of the command line ProcessHandle reports (see ServerSlot).
        add("-D${ServerSlot.DIR_PROPERTY}=${serverDir.absolutePath}")
        if (archive != null || recording != null) {
            // The JDK's base archive was built without the native access flag below, so the JVM
            // logs an "[error][cds]" line about it on every start, although the archive works. That
            // line would only mislead someone reading the server log. `jvmArgs` can turn it back on.
            add("-Xlog:cds=off")
            // The `aot` log tag exists from Java 24 on; older JVMs refuse to start with it.
            if (javaFeatureVersion >= 24) add("-Xlog:aot=off")
        }
        addAll(config.jvmArgs)
        if (archive != null) add("-XX:SharedArchiveFile=${archive.absolutePath}")
        if (recording != null && index == 0 && record) add("-XX:ArchiveClassesAtExit=${recording.tmp.absolutePath}")
        // Paperclip's manifest grants this to the jar; started from the class path, the JVM needs the flag.
        paper?.nativeAccess?.let { add("--enable-native-access=$it") }
        add("-Dassayer.port=$port")
        add("-Dassayer.enginePid=${ProcessHandle.current().pid()}")
        if (config.fastForwardTicks) add("-Dassayer.fastForwardTicks=true")
        config.bundlerRepoDir?.let { add("-DbundlerRepoDir=${it.absolutePath}") }
        add("-Dpaper.disableStartupVersionCheck=true")
        // A world template from before 26.1 is migrated on every run; skip Paper's 30 s warning delay.
        add("-Dpaper.disableMigrationDelay=true")
        add("-Dnet.kyori.ansi.colorLevel=none")
        add("-Dterminal.jline=false")
        add("-Dterminal.ansi=false")
        if (paper != null) {
            add("-cp")
            add(paper.classpath.joinToString(File.pathSeparator) { it.absolutePath })
            add(paper.mainClass)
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
     * exit. When the tests finished ([completed]) but no archive came out, it leaves a marker, so
     * later runs don't pay for recording again until the JDK, Paper build or `jvmArgs` change. A
     * run that crashed says nothing about recording and leaves no marker.
     */
    fun exited(index: Int, exitCode: Int, completed: Boolean) {
        val r = recording?.takeIf { index == 0 && !recorded } ?: return
        // Only the first process of server 1 records; after a restartServer() the later ones don't.
        recorded = true
        if (exitCode != 0 || r.tmp.length() == 0L) {
            r.tmp.delete()
            if (completed) runCatching { r.failed.createNewFile() }
            return
        }
        try {
            try {
                Files.move(r.tmp.toPath(), r.target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(r.tmp.toPath(), r.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            pruneArchives(r.target.parentFile)
        } catch (_: Exception) {
            r.tmp.delete()
        }
    }

    companion object {
        fun prepare(config: HarnessConfig): ServerLaunch {
            val paper = runCatching { extractedPaper(config) }.getOrNull()
                ?: return ServerLaunch(config, null, null, null)
            return runCatching { withArchive(config, paper) }.getOrNull() ?: ServerLaunch(config, paper, null, null)
        }

        private fun withArchive(config: HarnessConfig, paper: ExtractedPaper): ServerLaunch {
            val target = archiveFile(config, paper.classpath) ?: return ServerLaunch(config, paper, null, null)
            val failed = File(target.path + ".failed")
            return when {
                // Touched, so pruning removes the archives that were used least recently.
                target.isFile -> ServerLaunch(config, paper, target.apply { setLastModified(System.currentTimeMillis()) }, null)
                failed.exists() || !mayRecord(config) || !canRecord(config) -> ServerLaunch(config, paper, null, null)
                else -> {
                    target.parentFile.mkdirs()
                    // Recordings of runs that were killed; one from a run that is still going is younger.
                    target.parentFile.listFiles { f -> f.name.endsWith(".tmp") && f.lastModified() < System.currentTimeMillis() - STALE_MILLIS }
                        ?.forEach { it.delete() }
                    val tmp = File(target.parentFile, "${target.name}.${ProcessHandle.current().pid()}.tmp")
                    ServerLaunch(config, paper, null, Recording(tmp, target, failed))
                }
            }
        }

        private fun mayRecord(config: HarnessConfig): Boolean {
            if (!System.getenv("CI").isNullOrEmpty()) return false
            val inherited = listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS").flatMap { System.getenv(it).orEmpty().split(' ') }
            return (config.jvmArgs + inherited).none { arg -> AGENT_FLAGS.any { arg.startsWith(it) } }
        }

        /** Keeps the most recently used archives; each is about 180 MB and a new JDK or Paper build adds one. */
        private fun pruneArchives(dir: File) {
            dir.listFiles { f -> f.name.endsWith(".jsa") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(KEEP_ARCHIVES)
                ?.forEach { it.delete() }
        }

        /**
         * Paper's jars in Paperclip's class path order, extracting them with Paperclip's
         * patch-only mode first when needed. Null when there is no bundler cache or extraction
         * failed; the server then starts through Paperclip as before.
         */
        private fun extractedPaper(config: HarnessConfig): ExtractedPaper? {
            val repo = config.bundlerRepoDir ?: return null
            val (classpath, mainClass, nativeAccess) = JarFile(config.paperJar).use { jar ->
                fun text(name: String) = jar.getEntry(name)?.let { e -> jar.getInputStream(e).use { String(it.readBytes()) } }
                // Paperclip collects each list in a HashMap keyed by the jar's path and puts versions
                // before libraries. Iterating the same kind of map gives the same order, which matters
                // because some classes exist in more than one jar.
                fun list(kind: String): Collection<File> {
                    val jars = java.util.HashMap<String, File>()
                    text("META-INF/$kind.list").orEmpty().lines().filter { it.isNotBlank() }.forEach { line ->
                        val path = line.split('\t')[2]
                        jars[path] = File(repo, "$kind/$path")
                    }
                    return jars.values
                }
                Triple(
                    list("versions") + list("libraries"),
                    text("META-INF/main-class")?.trim() ?: return null,
                    jar.manifest?.mainAttributes?.getValue("Enable-Native-Access"),
                )
            }
            if (classpath.isEmpty()) return null
            val paper = ExtractedPaper(classpath, mainClass, nativeAccess)
            // Lists every jar with its size and time after a complete extraction, so a half-written
            // jar or one another Paper build wrote over is never used.
            val marker = File(repo, ".assayer-extracted-${config.paperJar.name}")
            fun stamp() = classpath.joinToString("\n") { "${it.absolutePath}:${it.length()}:${it.lastModified()}" }
            fun ready() = classpath.all { it.isFile } && marker.isFile && marker.readText() == stamp()
            if (ready()) return paper
            repo.mkdirs()
            FileChannel.open(File(repo, ".assayer.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    if (ready()) return paper
                    marker.delete()
                    // System properties from jvmArgs, such as a proxy or trust store the download needs.
                    val properties = config.jvmArgs.filter { it.startsWith("-D") }
                    val process = ProcessBuilder(
                        listOf(config.java.absolutePath) + properties +
                            listOf("-Dpaperclip.patchonly=true", "-DbundlerRepoDir=${repo.absolutePath}", "-jar", config.paperJar.absolutePath),
                    ).directory(repo).redirectErrorStream(true).redirectOutput(File(repo, "assayer-extract.log")).start()
                    // Keep the lock until Paperclip is gone, so no other run reads jars it is still writing.
                    try {
                        if (!process.waitFor(config.startupTimeoutSeconds, TimeUnit.SECONDS)) return null
                    } finally {
                        if (process.isAlive) process.destroyForcibly().waitFor()
                    }
                    if (process.exitValue() != 0 || !classpath.all { it.isFile }) return null
                    marker.writeText(stamp())
                }
            }
            return paper
        }

        /**
         * Whether the server JVM can record an archive with these `jvmArgs`: it must be HotSpot,
         * and some options, such as `--limit-modules`, make it refuse to start while recording.
         */
        private fun canRecord(config: HarnessConfig): Boolean {
            val out = File.createTempFile("assayer-flags", ".txt")
            val archive = File.createTempFile("assayer-probe", ".jsa")
            return try {
                val p = ProcessBuilder(
                    listOf(config.java.absolutePath) + config.jvmArgs +
                        listOf("-XX:ArchiveClassesAtExit=${archive.absolutePath}", "-XX:+PrintFlagsFinal", "-version"),
                ).redirectErrorStream(true).redirectOutput(out).start()
                val exited = try {
                    p.waitFor(30, TimeUnit.SECONDS)
                } finally {
                    if (p.isAlive) p.destroyForcibly().waitFor()
                }
                exited && p.exitValue() == 0 && Regex("\\sArchiveClassesAtExit\\s").containsMatchIn(out.readText())
            } catch (_: Exception) {
                false
            } finally {
                out.delete()
                archive.delete()
            }
        }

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

        private const val RECORDING_SECONDS = 120L
        private const val KEEP_ARCHIVES = 3
        private val STALE_MILLIS = TimeUnit.HOURS.toMillis(6)
        private val CDS_FLAGS = listOf("-Xshare", "SharedArchiveFile", "ArchiveClassesAtExit", "AutoCreateSharedArchive", "AOTCache", "AOTMode", "AOTConfiguration")
        private val AGENT_FLAGS = listOf("-agentlib", "-agentpath", "-javaagent", "-Xrunjdwp", "-Xdebug")
    }
}
