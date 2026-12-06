package de.chaoscaot.assayer.internal.engine

import de.chaoscaot.assayer.internal.RemoteFailure
import de.chaoscaot.assayer.internal.Wire
import de.chaoscaot.assayer.internal.readFailure
import de.chaoscaot.assayer.internal.readLongString
import de.chaoscaot.assayer.internal.readPath
import de.chaoscaot.assayer.internal.writePath
import org.junit.platform.engine.EngineExecutionListener
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.reporting.ReportEntry
import org.opentest4j.AssertionFailedError
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.ArrayDeque
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * One Paper server process in [serverDir], a [ServerSlot] it holds while it runs. It runs specs
 * from [SpecQueue] until none are left. [index] numbers the servers of this test JVM.
 */
internal class ServerSession(
    private val config: HarnessConfig,
    private val index: Int,
    private val serverDir: File,
    private val launch: ServerLaunch,
    /** The harness plugin, built once by the engine for every server. */
    private val runtimeJar: Lazy<File>,
) : AutoCloseable {
    private var process: Process? = null
    /** Whether [awaitExit] had to kill the current process. */
    private var killed = false
    /** Whether the current process was started again by `restartServer()`; it doesn't record the startup cache. */
    private var restarted = false
    private var output: Thread? = null
    /** Whether the server reported that every spec it took has run. */
    @Volatile private var completed = false
    private val logTail = ArrayDeque<String>()
    @Volatile private var startedAt: Long = 0
    private val label = serverDir.name
    private val logFile = File(serverDir, "logs/assayer-server.log")

    // What the engine knows about the specs this server took. Kept across restarts of the process.
    private val assigned = mutableListOf<SpecDescriptor>()
    private val byPath = HashMap<List<String>, TestDescriptor>()
    private val started = ArrayDeque<TestDescriptor>()
    private val reported = HashSet<TestDescriptor>()
    private val specStartedAt = HashMap<SpecDescriptor, Long>()
    /** Where the next process resumes after `restartServer()`. */
    private var resume: Resume? = null

    private class Resume(val spec: SpecDescriptor, val segment: Int, val testIndex: Int, val playerCount: Int, val enabledPlugins: List<String>)

    /**
     * Runs specs until the queue is empty. Throws if the server failed; specs it had taken are
     * already reported as failed then, and the caller fails the ones nobody took with the same error.
     */
    fun run(queue: SpecQueue, listener: EngineExecutionListener) {
        prepareServerDirectory()
        var restarts = 0
        try {
            while (true) {
                val crash = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { serverSocket ->
                    val socket = launch.starting {
                        try {
                            startServer(serverSocket.localPort, restarted = restarts > 0)
                            awaitConnection(serverSocket)
                        } catch (t: Throwable) {
                            stopProcess()
                            throw t
                        }
                    }
                    socket.soTimeout = TimeUnit.MINUTES.toMillis(10).toInt()
                    socket.use { exchange(it, queue, listener) }
                }
                awaitExit()
                if (crash != null) throw crash
                if (resume == null) return
                restarts++
                prepareRestart()
            }
        } catch (t: Throwable) {
            // After a restart, the spec that asked for it is still open.
            failOpen(listener, t)
            throw t
        }
    }

    /**
     * Readies the directory for the next process after `restartServer()`. It keeps the world,
     * plugin data and config files as the stopped server left them, so only the port changes.
     */
    private fun prepareRestart() {
        // A server that had to be killed, or crashed, may not have saved what the next tests read.
        val p = process!!
        if (killed) {
            throw ServerCrashedException(
                "The server did not stop within ${launch.shutdownTimeoutSeconds(index, recording = !restarted)}s for restartServer() and was killed",
                tail(),
            )
        }
        if (p.exitValue() != 0) throw ServerCrashedException("The server exited with code ${p.exitValue()} when stopping for restartServer()", tail())
        launch.exited(index, p.exitValue(), completed = true)
        // The process has exited, so its output ends; the next process appends to the same log.
        output?.join(30_000)
        if (output?.isAlive == true) throw ServerCrashedException("The server's output did not end after it stopped for restartServer()", tail())
        logFile.appendText("---- restartServer(): starting the server again ----\n")
        startedAt = 0
        // Connections of the stopped server can still hold its port (see freePort). A port the
        // build script set stays.
        val fixedPort = config.serverProperties["server-port"]?.toIntOrNull()
        if (fixedPort == null) {
            val file = File(serverDir, "server.properties")
            val properties = loadProperties(file)
            properties["server-port"] = freePort().toString()
            file.outputStream().use { properties.store(it, "Generated by Assayer") }
        } else {
            awaitPortFree(fixedPort)
        }
    }

    // ---- server directory ----

    private fun prepareServerDirectory() {
        check(config.eulaAccepted) { EULA_MESSAGE }
        validateSetup()
        clearIfNewerVersion(serverDir)
        val dir = serverDir.apply { mkdirs() }
        removeStaleServerFiles(dir)
        File(dir, "eula.txt").writeText("eula=true\n")

        val properties = linkedMapOf(
            "online-mode" to "false",
            "white-list" to "false",
            "enforce-whitelist" to "false",
            "level-type" to "minecraft:flat",
            "generator-settings" to FLAT_LAYERS,
            "generate-structures" to "false",
            "spawn-protection" to "0",
            "view-distance" to "4",
            "simulation-distance" to "4",
            "max-players" to "200",
            "enforce-secure-profile" to "false",
            "sync-chunk-writes" to "false",
            "allow-nether" to "false",
            "level-name" to config.worldName,
            "server-ip" to "127.0.0.1",
            "server-port" to freePort().toString(),
            "motd" to "Assayer",
        )
        // A server.properties copied from a real server must not switch on online mode or take a fixed port.
        val required = (HARNESS_KEYS + "level-name").associateWith { properties.getValue(it) }
        for (root in config.serverFiles) {
            val file = File(root, "server.properties")
            if (file.isFile) loadProperties(file).forEach { (k, v) -> properties[k.toString()] = v.toString() }
        }
        properties.putAll(required)
        properties.putAll(config.serverProperties)
        File(dir, "server.properties").outputStream().use { out ->
            Properties().apply { putAll(properties) }.store(out, "Generated by Assayer")
        }

        val bukkitYml = File(dir, "bukkit.yml")
        if (!bukkitYml.exists()) bukkitYml.writeText("settings:\n  allow-end: false\n  connection-throttle: -1\n")
        File(dir, "plugins/bStats").mkdirs()
        File(dir, "plugins/bStats/config.yml").writeText("enabled: false\n")

        val levelName = properties.getValue("level-name")
        if (config.freshWorld) {
            // The world, plus the separate nether and end folders of worlds from before 26.1.
            listOf(levelName, "${levelName}_nether", "${levelName}_the_end").forEach { File(dir, it).deleteRecursively() }
        }
        val worldDir = File(dir, levelName)
        config.worldTemplate?.takeIf { !worldDir.exists() }?.let { template ->
            // Copy next to the world and move it into place, so an interrupted copy is never mistaken for a world.
            val staging = File(dir, "$levelName.assayer-copy").apply { deleteRecursively() }
            template.copyRecursively(staging)
            File(staging, "session.lock").delete()
            check(staging.renameTo(worldDir)) { "Could not move the world template into $worldDir" }
        }

        val plugins = File(dir, "plugins").apply { mkdirs() }
        plugins.listFiles { f -> f.isFile && f.name.endsWith(".jar") }?.forEach { check(it.delete()) { "Could not delete $it" } }
        config.pluginJars.forEach { jar ->
            // Projects in different directories can produce jars with the same name.
            val target = generateSequence(0) { it + 1 }
                .map { File(plugins, if (it == 0) jar.name else "$it-${jar.name}") }
                .first { !it.exists() && !it.name.equals("assayer-runtime.jar", ignoreCase = true) }
            jar.copyTo(target)
        }
        runtimeJar.value.copyTo(File(plugins, "assayer-runtime.jar"))
        copyServerFiles(dir)
        disableNether(dir, properties["allow-nether"]?.toBooleanStrictOrNull() ?: true)
    }

    /**
     * Paper 26 ignores allow-nether in server.properties and reads misc.enable-nether instead. A
     * paper-global.yml from [HarnessConfig.serverFiles] is left as the user wrote it.
     */
    private fun disableNether(dir: File, enableNether: Boolean) {
        val paperGlobal = File(dir, PAPER_GLOBAL)
        if (!paperGlobal.isFile) {
            paperGlobal.parentFile.mkdirs()
            paperGlobal.writeText("misc:\n  enable-nether: $enableNether\n")
            return
        }
        val text = paperGlobal.readText()
        val key = Regex("(?m)^(\\s+enable-nether:).*$")
        // `misc:` (maybe with a comment), then blank or comment lines, then its first key, whose indent the new key copies.
        val misc = Regex("(?m)^misc:[ \t]*(#.*)?\r?\n(?:[ \t]*(?:#.*)?\r?\n)*([ \t]+)(?=[^#\\s])")
        val updated = when {
            // A paper-global.yml from serverFiles that sets the key keeps its value.
            key.containsMatchIn(text) -> if (PAPER_GLOBAL in serverFiles()) return else key.replace(text) { "${it.groupValues[1]} $enableNether" }
            misc.containsMatchIn(text) -> misc.find(text)!!.let { text.replaceRange(it.range, "${it.value}enable-nether: $enableNether\n${it.groupValues[2]}") }
            Regex("(?m)^misc:").containsMatchIn(text) -> return
            else -> text.trimEnd() + "\nmisc:\n  enable-nether: $enableNether\n"
        }
        if (updated != text) paperGlobal.writeText(updated)
    }

    /** Relative paths of the user's server files; later roots win. server.properties is merged instead. */
    private fun serverFiles(): Map<String, File> = buildMap {
        for (root in config.serverFiles.filter { it.isDirectory }) {
            root.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                if (relative != "server.properties" && relative != "eula.txt") put(relative, file)
            }
        }
    }

    /** Deletes files copied by an earlier run whose source was removed, so they stop applying. */
    private fun removeStaleServerFiles(dir: File) {
        val manifest = File(dir, SERVER_FILES_MANIFEST)
        if (!manifest.isFile) return
        val current = serverFiles().keys
        manifest.readLines().filter { it.isNotBlank() && it !in current }.forEach { File(dir, it).delete() }
    }

    /** Copies the user's server files over the generated defaults and records them for [removeStaleServerFiles]. */
    private fun copyServerFiles(dir: File) {
        val files = serverFiles()
        // Record first, so files from a copy that fails halfway are still removed later.
        File(dir, SERVER_FILES_MANIFEST).writeText(files.keys.joinToString("\n"))
        files.forEach { (relative, file) -> file.copyTo(File(dir, relative), overwrite = true) }
    }

    private fun validateSetup() {
        config.serverFiles.firstOrNull { it.exists() && !it.isDirectory }
            ?.let { error("assayer.serverFiles must contain directories, but $it is a file") }
        config.serverFiles.firstOrNull { !it.exists() && it !in config.optionalServerFiles }
            ?.let { error("assayer.serverFiles directory $it does not exist") }
        val levelName = config.serverProperties["level-name"] ?: config.worldName
        require(
            levelName.isNotBlank() && '/' !in levelName && '\\' !in levelName && levelName != "." && levelName != ".." &&
                RESERVED_NAMES.none { it.equals(levelName, ignoreCase = true) },
        ) {
            "The world name '$levelName' (assayer.worldName or serverProperties level-name) must be a plain directory " +
                "name other than ${RESERVED_NAMES.joinToString()}"
        }
        config.worldTemplate?.let { template ->
            require(template.isDirectory) { "assayer.worldTemplate $template is not a directory" }
            val reset = listOf(levelName, "${levelName}_nether", "${levelName}_the_end").map { File(serverDir, it).canonicalFile.toPath() }
            require(reset.none { template.canonicalFile.toPath().startsWith(it) }) {
                "assayer.worldTemplate $template is inside the world Assayer resets before each run; copy it somewhere else first"
            }
        }
        val jars = serverFiles().keys.filter { PLUGIN_JAR.matches(it) }
        require(jars.isEmpty()) {
            "assayer.serverFiles contains plugin jars $jars. They would replace or sit next to the plugins Assayer " +
                "installs; add them with `assayer { extraPlugins.from(...) }` instead."
        }
        val bad = config.serverArgs.filter { paperOption(it) in MANAGED_OPTIONS }
        require(bad.isEmpty()) {
            "serverArgs $bad would change settings, directories or config files Assayer manages. " +
                "Use worldName, serverProperties or serverFiles instead."
        }
    }

    /**
     * The Paper option [arg] selects, resolved like Paper's parser (jopt-simple): an exact name or a
     * unique prefix of one, after `--` or after a single `-`, else a short option with an attached value.
     */
    private fun paperOption(arg: String): String? {
        fun resolve(name: String) = name.takeIf { it in PAPER_OPTIONS } ?: PAPER_OPTIONS.filter { it.startsWith(name) }.singleOrNull()
        return when {
            arg.startsWith("--") -> arg.drop(2).substringBefore('=').takeIf { it.isNotEmpty() }?.let(::resolve)
            arg.startsWith("-") && arg.length > 1 ->
                arg.drop(1).substringBefore('=').takeIf { it.length > 1 }?.let(::resolve) ?: arg[1].toString().takeIf { it in PAPER_OPTIONS }
            else -> null
        }
    }

    /** Minecraft writes server.properties as UTF-8 and falls back to ISO-8859-1 when reading; do the same. */
    private fun loadProperties(file: File): Properties = try {
        Properties().apply {
            java.io.InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)).use { load(it) }
        }
    } catch (_: java.nio.charset.CharacterCodingException) {
        Properties().apply { file.inputStream().use { load(it) } }
    }

    // ---- process ----

    private fun startServer(port: Int, restarted: Boolean) {
        logFile.parentFile.mkdirs()
        killed = false
        this.restarted = restarted
        val p = ProcessBuilder(launch.command(index, port, serverDir, record = !restarted))
            .directory(serverDir)
            .redirectErrorStream(true)
            .start()
        process = p
        ServerSlot.recordServer(serverDir, p)
        output = Thread({ pumpOutput(p, restarted) }, "assayer-$label-output").apply { isDaemon = true }.also { it.start() }
    }

    private fun pumpOutput(p: Process, append: Boolean) {
        java.io.FileOutputStream(logFile, append).bufferedWriter().use { log ->
            p.inputStream.bufferedReader().forEachLine { line ->
                log.appendLine(line)
                log.flush()
                synchronized(logTail) {
                    logTail.addLast(line)
                    if (logTail.size > 60) logTail.removeFirst()
                }
                if (startedAt == 0L && "Done (" in line && "For help" in line) startedAt = System.nanoTime()
                if (config.showServerOutput) println("[$label] $line")
            }
        }
    }

    private fun awaitConnection(serverSocket: ServerSocket): Socket {
        serverSocket.soTimeout = 1000
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(config.startupTimeoutSeconds)
        while (System.nanoTime() < deadline) {
            try {
                return serverSocket.accept()
            } catch (_: SocketTimeoutException) {
                val p = process!!
                if (!p.isAlive) throw ServerCrashedException("The server exited with code ${p.exitValue()} before running tests", tail())
                if (startedAt != 0L && System.nanoTime() - startedAt > TimeUnit.SECONDS.toNanos(30)) {
                    throw ServerCrashedException("The server started but the harness plugin never connected (did it fail to load?)", tail())
                }
            }
        }
        throw ServerCrashedException("The server did not start within ${config.startupTimeoutSeconds}s", tail())
    }

    private fun awaitExit() {
        val p = process ?: return
        if (!p.waitFor(launch.shutdownTimeoutSeconds(index, recording = !restarted), TimeUnit.SECONDS)) {
            killed = true
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun stopProcess() {
        val p = process ?: return
        if (p.isAlive) {
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        p.waitFor(10, TimeUnit.SECONDS)
        // The log writer finishes the last lines before the slot, and its log file, can go to another run.
        output?.join(5_000)
    }

    override fun close() {
        val p = process ?: return
        stopProcess()
        if (!p.isAlive) ServerSlot.forgetServer(serverDir)
        launch.exited(index, if (p.isAlive) -1 else p.exitValue(), completed)
    }

    private fun tail(): String = synchronized(logTail) { logTail.joinToString("\n") } +
        "\n(full log: ${logFile.absolutePath})"

    // ---- protocol ----

    /** Returns the error that ended the exchange early, or null after a normal finish. */
    private fun exchange(socket: Socket, queue: SpecQueue, listener: EngineExecutionListener): Throwable? {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

        try {
            // Inside the try: after a restart, a server that dies here leaves its spec open.
            check(input.readInt() == Wire.HELLO) { "Unexpected handshake from server" }
            val version = input.readInt()
            check(version == Wire.VERSION) { "Harness version mismatch (engine ${Wire.VERSION}, server $version)" }
            while (true) {
                when (val type = input.readInt()) {
                    Wire.NEXT -> {
                        val resumed = resume
                        resume = null
                        val spec = resumed?.spec ?: queue.next()
                        if (spec == null) {
                            output.writeInt(Wire.END)
                        } else {
                            if (resumed == null) {
                                assigned += spec
                                byPath[spec.wirePath] = spec
                                spec.descendants.forEach { byPath[it.wirePath] = it }
                            }
                            output.writeInt(Wire.SPEC)
                            output.writeUTF(spec.wirePath.single())
                            output.writeInt(resumed?.segment ?: 0)
                            output.writeInt(resumed?.testIndex ?: 0)
                            output.writeInt(resumed?.playerCount ?: 0)
                            output.writePath(resumed?.enabledPlugins.orEmpty())
                            val tests = spec.descendants.filter { it.isTest }
                            output.writeInt(tests.size)
                            tests.forEach { output.writePath(it.wirePath.drop(1)) }
                        }
                        output.flush()
                    }
                    Wire.STARTED -> byPath[input.readPath()]?.let {
                        // A spec that registers its restartServer() calls differently on the restarted server can run a test again.
                        check(it !in reported) {
                            "${it.displayName} ran twice; register tests and restartServer() calls the same way on every server"
                        }
                        listener.executionStarted(it)
                        started.push(it)
                        reported += it
                        if (it is SpecDescriptor) specStartedAt[it] = System.nanoTime()
                    }
                    Wire.FINISHED -> {
                        val d = byPath[input.readPath()]
                        val status = input.readInt()
                        val failure = input.readFailure()
                        if (d != null) {
                            started.remove(d)
                            // The server's copy of the spec lacks a test the engine discovered, e.g. test
                            // classes from an older Gradle run under another test runner.
                            if (status == Wire.STATUS_SUCCESSFUL) {
                                d.children.filter { it !in reported }.forEach {
                                    listener.executionSkipped(it, NOT_ON_SERVER)
                                    reported += it
                                }
                            }
                            listener.executionFinished(d, result(status, failure))
                            if (d is SpecDescriptor) specStartedAt[d]?.let { queue.recordDuration(d, (System.nanoTime() - it) / 1e9) }
                        }
                    }
                    Wire.SKIPPED -> {
                        val d = byPath[input.readPath()]
                        val reason = input.readUTF()
                        if (d != null) {
                            listener.executionSkipped(d, reason)
                            reported += d
                        }
                    }
                    Wire.REPORT -> {
                        val d = byPath[input.readPath()]
                        val key = input.readUTF()
                        val value = input.readLongString()
                        if (d != null) listener.reportingEntryPublished(d, ReportEntry.from(key, value))
                    }
                    Wire.RESTART -> {
                        val spec = byPath[listOf(input.readUTF())] as? SpecDescriptor
                        val segment = input.readInt()
                        val testIndex = input.readInt()
                        val playerCount = input.readInt()
                        val enabledPlugins = input.readPath()
                        check(spec != null && spec in started) { "The server asked to restart for a spec it is not running" }
                        resume = Resume(spec, segment, testIndex, playerCount, enabledPlugins)
                        return null
                    }
                    Wire.DONE -> {
                        // The runtime also says DONE after its runner failed; then something is still open.
                        if (started.isEmpty() && assigned.all { it in reported }) {
                            completed = true
                            return null
                        }
                        throw ServerCrashedException("The server stopped running specs before they finished", tail())
                    }
                    else -> error("Unknown message type $type")
                }
            }
        } catch (e: Throwable) {
            val crash = when (e) {
                is EOFException -> ServerCrashedException("The server stopped while tests were running", tail())
                is SocketTimeoutException -> ServerCrashedException("The server stopped responding (main thread blocked?)", tail())
                else -> e
            }
            failOpen(listener, crash)
            return crash
        }
    }

    /** Fails what this server started and didn't finish, and the specs it took but never started. */
    private fun failOpen(listener: EngineExecutionListener, crash: Throwable) {
        while (started.isNotEmpty()) listener.executionFinished(started.pop(), TestExecutionResult.failed(crash))
        assigned.filter { it !in reported }.forEach {
            listener.executionStarted(it)
            listener.executionFinished(it, TestExecutionResult.failed(crash))
            reported += it
        }
    }

    private fun result(status: Int, failure: RemoteFailure?): TestExecutionResult = when (status) {
        Wire.STATUS_SUCCESSFUL -> TestExecutionResult.successful()
        Wire.STATUS_ABORTED -> TestExecutionResult.aborted(failure?.toThrowable())
        else -> TestExecutionResult.failed(failure?.toThrowable() ?: AssertionError("failed"))
    }

    /**
     * Paper can't read configs or worlds that a newer Minecraft version wrote, so after a switch to
     * an older `paperVersion` the server directory starts over. The same or a newer version keeps it.
     */
    private fun clearIfNewerVersion(dir: File) {
        val target = config.paperVersion ?: return
        val history = listOf(".paper/version_history.json", "version_history.json").map { File(dir, it) }.firstOrNull { it.isFile } ?: return
        // {"oldVersion": "... (MC: 26.2)", "currentVersion": "... (MC: 26.3)"}: the last run's version is currentVersion.
        val previous = Regex("\"currentVersion\"\\s*:\\s*\"[^\"]*\\(MC: ([0-9.]+)\\)").find(history.readText())?.groupValues?.get(1) ?: return
        if (HarnessLine.compareVersions(previous, target) > 0) dir.deleteRecursively()
    }

    /**
     * Without SO_REUSEADDR, so the port isn't one a closed connection still holds in TIME_WAIT: Paper
     * binds without it and would fail. Harness clients before 26.3 connect over TCP and leave those.
     */
    /** Waits until Paper can bind [port] again, i.e. connections of the stopped server left TIME_WAIT. */
    private fun awaitPortFree(port: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
        while (true) {
            val free = runCatching {
                ServerSocket().use {
                    it.reuseAddress = false
                    it.bind(InetSocketAddress(port))
                }
            }.isSuccess
            if (free) return
            if (System.nanoTime() > deadline) throw ServerCrashedException("server-port $port was still in use 90s after the server stopped for restartServer()", tail())
            Thread.sleep(1_000)
        }
    }

    private fun freePort(): Int = ServerSocket().use {
        it.reuseAddress = false
        it.bind(InetSocketAddress(0))
        it.localPort
    }
}

private const val NOT_ON_SERVER = "not in the server's copy of the spec: test names must not change between " +
    "discovery and the run, and the server runs the test classes the Gradle task assayerConfig last built"

/** server.properties keys the harness needs; only `serverProperties` in the build script can change them. */
private val HARNESS_KEYS = listOf("online-mode", "enforce-secure-profile", "white-list", "enforce-whitelist", "server-ip", "server-port")

/** Every option of Paper 26.3's command line (org.bukkit.craftbukkit.Main), including aliases. */
private val PAPER_OPTIONS = setOf(
    "?", "help", "c", "config", "P", "plugins", "h", "host", "server-ip", "W", "world-dir", "universe", "world-container",
    "w", "world", "level-name", "p", "port", "server-port", "serverId", "jfrProfile", "pidFile", "o", "online-mode",
    "s", "size", "max-players", "b", "bukkit-settings", "C", "commands-settings", "forceUpgrade", "eraseCache",
    "recreateRegionFiles", "safeMode", "nogui", "nojline", "noconsole", "v", "version", "demo", "bonusChest",
    "initSettings", "S", "spigot-settings", "paper-dir", "paper-settings-directory", "paper", "paper-settings",
    "add-plugin", "add-extra-plugin-jar", "add-plugin-dir", "add-extra-plugin-dir", "server-name",
)

/** Options that would change the directories, config files, network settings or online mode Assayer manages. */
private val MANAGED_OPTIONS = setOf(
    "c", "config", "P", "plugins", "h", "host", "server-ip", "W", "world-dir", "universe", "world-container",
    "w", "world", "level-name", "p", "port", "server-port", "o", "online-mode", "b", "bukkit-settings",
    "C", "commands-settings", "S", "spigot-settings", "paper-dir", "paper-settings-directory",
)

private val PLUGIN_JAR = Regex("plugins/[^/]+\\.jar", RegexOption.IGNORE_CASE)

/** Directories and files in the server directory that a world folder must not replace. */
private val RESERVED_NAMES = listOf(
    "plugins", "config", "logs", "libraries", "cache", "versions",
    "server.properties", "bukkit.yml", "spigot.yml", "commands.yml", "eula.txt", SERVER_FILES_MANIFEST,
)

internal const val EULA_MESSAGE =
    "Running a Minecraft server requires accepting the Minecraft EULA (https://aka.ms/MinecraftEULA). " +
        "Set `assayer { acceptEula = true }` in your build script to confirm you accept it."
private const val SERVER_FILES_MANIFEST = ".assayer-server-files"
private const val PAPER_GLOBAL = "config/paper-global.yml"

private const val FLAT_LAYERS =
    "{\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},{\"block\":\"minecraft:dirt\",\"height\":2}," +
        "{\"block\":\"minecraft:grass_block\",\"height\":1}],\"biome\":\"minecraft:plains\",\"features\":false,\"lakes\":false}"

internal class ServerCrashedException(message: String, logTail: String) :
    RuntimeException("$message\n--- last server log lines ---\n$logTail")

/** Exception standing in for a server-side exception whose class may not exist in this JVM. */
class RemoteTestException(val remoteClassName: String, message: String?) : RuntimeException(message) {
    override fun toString(): String = if (message == null) remoteClassName else "$remoteClassName: $message"
}

internal fun RemoteFailure.toThrowable(): Throwable {
    val t: Throwable = when {
        expected != null || actual != null -> AssertionFailedError(message, expected, actual)
        isAssertion(className) -> AssertionError(message)
        else -> RemoteTestException(className, message)
    }
    t.stackTrace = stack.toTypedArray()
    cause?.let { t.initCause(it.toThrowable()) }
    return t
}

private fun isAssertion(className: String) =
    className == "java.lang.AssertionError" || className.endsWith("AssertionError") || className.endsWith("AssertionFailedError") ||
        className.endsWith("ServerErrorException")
