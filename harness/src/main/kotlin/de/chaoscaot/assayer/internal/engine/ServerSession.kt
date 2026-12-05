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
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/** One Paper server process for one test run. */
internal class ServerSession(private val config: HarnessConfig) : AutoCloseable {
    private var process: Process? = null
    private val logTail = ArrayDeque<String>()
    @Volatile private var startedAt: Long = 0
    private val logFile = File(config.serverDir, "logs/assayer-server.log")

    fun run(specs: List<SpecDescriptor>, listener: EngineExecutionListener) {
        prepareServerDirectory()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { serverSocket ->
            startServer(serverSocket.localPort)
            val socket = awaitConnection(serverSocket)
            socket.soTimeout = TimeUnit.MINUTES.toMillis(10).toInt()
            socket.use { exchange(it, specs, listener) }
        }
        awaitExit()
    }

    // ---- server directory ----

    private fun prepareServerDirectory() {
        check(config.eulaAccepted) {
            "Running a Minecraft server requires accepting the Minecraft EULA (https://aka.ms/MinecraftEULA). " +
                "Set `assayer { acceptEula = true }` in your build script to confirm you accept it."
        }
        val dir = config.serverDir.apply { mkdirs() }
        File(dir, "eula.txt").writeText("eula=true\n")

        val properties = linkedMapOf(
            "online-mode" to "false",
            "white-list" to "false",
            "enforce-whitelist" to "false",
            "level-type" to "minecraft\\:flat",
            "generator-settings" to FLAT_LAYERS,
            "generate-structures" to "false",
            "spawn-protection" to "0",
            "view-distance" to "4",
            "simulation-distance" to "4",
            "max-players" to "200",
            "enforce-secure-profile" to "false",
            "sync-chunk-writes" to "false",
            "allow-nether" to "false",
            "server-ip" to "127.0.0.1",
            "server-port" to freePort().toString(),
            "motd" to "Assayer",
        )
        properties.putAll(config.serverProperties)
        File(dir, "server.properties").writeText(properties.entries.joinToString("\n", postfix = "\n") { "${it.key}=${it.value}" })

        val bukkitYml = File(dir, "bukkit.yml")
        if (!bukkitYml.exists()) bukkitYml.writeText("settings:\n  allow-end: false\n  connection-throttle: -1\n")
        File(dir, "plugins/bStats").mkdirs()
        File(dir, "plugins/bStats/config.yml").writeText("enabled: false\n")

        if (config.freshWorld) {
            val levelName = properties["level-name"] ?: "world"
            dir.listFiles()?.filter { it.isDirectory && (it.name == levelName || it.name.startsWith("${levelName}_")) }
                ?.forEach { it.deleteRecursively() }
        }

        val plugins = File(dir, "plugins").apply { mkdirs() }
        plugins.listFiles { f -> f.isFile && f.name.endsWith(".jar") }?.forEach { check(it.delete()) { "Could not delete $it" } }
        val pluginNames = config.pluginJars.map { jar ->
            // Projects in different directories can produce jars with the same name.
            val target = generateSequence(0) { it + 1 }
                .map { File(plugins, if (it == 0) jar.name else "$it-${jar.name}") }
                .first { !it.exists() && !it.name.equals("assayer-runtime.jar", ignoreCase = true) }
            jar.copyTo(target)
            pluginName(jar)
        }
        writeHarnessPlugin(File(plugins, "assayer-runtime.jar"), pluginNames)
    }

    private fun pluginName(jar: File): String = JarFile(jar).use { jf ->
        val entry = jf.getEntry("paper-plugin.yml") ?: jf.getEntry("plugin.yml")
            ?: error("$jar contains neither paper-plugin.yml nor plugin.yml")
        jf.getInputStream(entry).bufferedReader().lineSequence()
            .firstOrNull { it.startsWith("name:") }
            ?.substringAfter(':')?.trim()?.trim('"', '\'')
            ?: error("No name in ${entry.name} of $jar")
    }

    /**
     * Builds the harness plugin: a descriptor plus every class on the server classpath (test
     * classes, the harness, their libraries). They must live in the plugin jar itself: only the
     * plugin's own classloader can see the plugin under test through `join-classpath`.
     */
    private fun writeHarnessPlugin(target: File, dependsOn: List<String>) {
        val yml = buildString {
            appendLine("name: Assayer")
            appendLine("version: '1'")
            appendLine("main: de.chaoscaot.assayer.internal.runtime.HarnessPlugin")
            appendLine("api-version: '${apiVersion()}'")
            if (dependsOn.isNotEmpty()) {
                appendLine("dependencies:")
                appendLine("  server:")
                dependsOn.forEach {
                    appendLine("    '$it':")
                    appendLine("      load: BEFORE")
                    appendLine("      required: true")
                    appendLine("      join-classpath: true")
                }
            }
        }
        val manifest = Manifest().apply { mainAttributes.putValue("Manifest-Version", "1.0") }
        val seen = HashSet<String>()
        val services = LinkedHashMap<String, StringBuilder>()
        JarOutputStream(target.outputStream().buffered(), manifest).use { out ->
            fun add(name: String, bytes: () -> ByteArray) {
                when {
                    name.startsWith("META-INF/services/") && !name.endsWith("/") ->
                        services.getOrPut(name) { StringBuilder() }.append(String(bytes())).append('\n')
                    skipEntry(name) -> {}
                    seen.add(name) -> {
                        out.putNextEntry(ZipEntry(name))
                        out.write(bytes())
                        out.closeEntry()
                    }
                }
            }
            out.putNextEntry(ZipEntry("paper-plugin.yml"))
            out.write(yml.toByteArray())
            out.closeEntry()
            for (entry in config.serverClasspath) {
                when {
                    entry.isDirectory -> entry.walkTopDown().filter { it.isFile }.forEach { f ->
                        add(f.relativeTo(entry).invariantSeparatorsPath) { f.readBytes() }
                    }
                    entry.isFile && entry.extension == "jar" -> JarFile(entry).use { jar ->
                        jar.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                            add(e.name) { jar.getInputStream(e).use { it.readBytes() } }
                        }
                    }
                }
            }
            services.forEach { (name, content) ->
                out.putNextEntry(ZipEntry(name))
                out.write(content.toString().toByteArray())
                out.closeEntry()
            }
        }
    }

    private fun skipEntry(name: String): Boolean {
        val upper = name.uppercase()
        return name == "module-info.class" || name.endsWith("/module-info.class") || upper == "META-INF/MANIFEST.MF" ||
            (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".DSA") || upper.endsWith(".RSA") || upper.endsWith(".EC"))) ||
            name == "plugin.yml" || name == "paper-plugin.yml"
    }

    /** `26.3` from the paper-api on the classpath (apiVersioning.json), else a safe default. */
    private fun apiVersion(): String {
        val json = javaClass.classLoader.getResourceAsStream("apiVersioning.json")?.use { String(it.readBytes()) }
        return json?.let { Regex("\"currentApiVersion\"\\s*:\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) } ?: "1.21"
    }

    // ---- process ----

    private fun startServer(port: Int) {
        val command = buildList {
            add(config.java.absolutePath)
            addAll(config.jvmArgs)
            add("-Dassayer.port=$port")
            config.bundlerRepoDir?.let { add("-DbundlerRepoDir=${it.absolutePath}") }
            add("-Dpaper.disableStartupVersionCheck=true")
            add("-Dnet.kyori.ansi.colorLevel=none")
            add("-Dterminal.jline=false")
            add("-Dterminal.ansi=false")
            add("-jar")
            add(config.paperJar.absolutePath)
            add("--nogui")
        }
        logFile.parentFile.mkdirs()
        val p = ProcessBuilder(command)
            .directory(config.serverDir)
            .redirectErrorStream(true)
            .start()
        process = p
        Thread({ pumpOutput(p) }, "assayer-server-output").apply { isDaemon = true }.start()
    }

    private fun pumpOutput(p: Process) {
        logFile.bufferedWriter().use { log ->
            p.inputStream.bufferedReader().forEachLine { line ->
                log.appendLine(line)
                log.flush()
                synchronized(logTail) {
                    logTail.addLast(line)
                    if (logTail.size > 60) logTail.removeFirst()
                }
                if (startedAt == 0L && "Done (" in line && "For help" in line) startedAt = System.nanoTime()
                if (config.showServerOutput) println("[server] $line")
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
        if (!p.waitFor(config.shutdownTimeoutSeconds, TimeUnit.SECONDS)) {
            p.destroy()
            if (!p.waitFor(10, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }

    override fun close() {
        process?.takeIf { it.isAlive }?.let {
            it.destroy()
            if (!it.waitFor(10, TimeUnit.SECONDS)) it.destroyForcibly()
        }
    }

    private fun tail(): String = synchronized(logTail) { logTail.joinToString("\n") } +
        "\n(full log: ${logFile.absolutePath})"

    // ---- protocol ----

    private fun exchange(socket: Socket, specs: List<SpecDescriptor>, listener: EngineExecutionListener) {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

        check(input.readInt() == Wire.HELLO) { "Unexpected handshake from server" }
        val version = input.readInt()
        check(version == Wire.VERSION) { "Harness version mismatch (engine ${Wire.VERSION}, server $version)" }

        output.writeInt(Wire.RUN)
        output.writeInt(specs.size)
        for (spec in specs) {
            output.writeUTF(spec.wirePath.single())
            val tests = spec.descendants.filter { it.isTest }
            output.writeInt(tests.size)
            tests.forEach { output.writePath(it.wirePath.drop(1)) }
        }
        output.flush()

        val byPath = HashMap<List<String>, TestDescriptor>()
        specs.forEach { spec -> byPath[spec.wirePath] = spec; spec.descendants.forEach { byPath[it.wirePath] = it } }
        val started = ArrayDeque<TestDescriptor>()
        val reported = HashSet<TestDescriptor>()

        try {
            loop@ while (true) {
                when (val type = input.readInt()) {
                    Wire.STARTED -> byPath[input.readPath()]?.let {
                        listener.executionStarted(it)
                        started.push(it)
                        reported += it
                    }
                    Wire.FINISHED -> {
                        val d = byPath[input.readPath()]
                        val status = input.readInt()
                        val failure = input.readFailure()
                        if (d != null) {
                            started.remove(d)
                            listener.executionFinished(d, result(status, failure))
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
                    Wire.DONE -> break@loop
                    else -> error("Unknown message type $type")
                }
            }
        } catch (e: Exception) {
            val crash = when (e) {
                is EOFException -> ServerCrashedException("The server stopped while tests were running", tail())
                is SocketTimeoutException -> ServerCrashedException("The server stopped responding (main thread blocked?)", tail())
                else -> e
            }
            while (started.isNotEmpty()) listener.executionFinished(started.pop(), TestExecutionResult.failed(crash))
            specs.filter { it !in reported }.forEach {
                listener.executionStarted(it)
                listener.executionFinished(it, TestExecutionResult.failed(crash))
            }
        }
    }

    private fun result(status: Int, failure: RemoteFailure?): TestExecutionResult = when (status) {
        Wire.STATUS_SUCCESSFUL -> TestExecutionResult.successful()
        Wire.STATUS_ABORTED -> TestExecutionResult.aborted(failure?.toThrowable())
        else -> TestExecutionResult.failed(failure?.toThrowable() ?: AssertionError("failed"))
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}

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
