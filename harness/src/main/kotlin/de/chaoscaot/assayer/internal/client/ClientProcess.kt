package de.chaoscaot.assayer.internal.client

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * One running vanilla client, started with the agent (client-agent) as main class, which takes
 * requests over a loopback socket. The client halts when that socket closes, so it never
 * outlives the server that started it.
 */
internal class ClientProcess private constructor(
    private val process: Process,
    private val socket: Socket,
    val gameDir: File,
    val log: File,
) {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
    private val pending = ConcurrentHashMap<Int, CompletableFuture<String>>()
    private val ids = AtomicInteger()

    val isAlive: Boolean get() = process.isAlive && !socket.isClosed

    init {
        Thread(::readResponses, "Assayer real client ${gameDir.name}").apply { isDaemon = true }.start()
    }

    /** Sends a request and suspends until the client answered it; throws with the client's error. */
    suspend fun call(verb: String, vararg args: String, timeout: Duration = 10.seconds): String {
        val id = ids.incrementAndGet()
        val future = CompletableFuture<String>()
        pending[id] = future
        try {
            send(id, verb, args)
            return withTimeoutOrNull(timeout) { future.await() }
                ?: throw IllegalStateException("The real client did not answer '$verb' within $timeout; its log is $log")
        } finally {
            pending.remove(id)
        }
    }

    /** Sends a request without waiting for the answer. */
    fun callAsync(verb: String, vararg args: String) {
        runCatching { send(ids.incrementAndGet(), verb, args) }
    }

    @Synchronized
    private fun send(id: Int, verb: String, args: Array<out String>) {
        try {
            output.writeInt(id)
            output.writeUTF(verb)
            output.writeInt(args.size)
            args.forEach { writeString(it) }
            output.flush()
        } catch (e: IOException) {
            throw IllegalStateException("The real client is gone; its log is $log", e)
        }
    }

    private fun writeString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    private fun readResponses() {
        try {
            while (true) {
                val id = input.readInt()
                val ok = input.readBoolean()
                val text = ByteArray(input.readInt()).also { input.readFully(it) }.toString(StandardCharsets.UTF_8)
                val future = pending[id] ?: continue
                if (ok) future.complete(text) else future.completeExceptionally(IllegalStateException("The real client failed: $text"))
            }
        } catch (_: IOException) {
            val gone = IllegalStateException("The real client exited; its log is $log")
            pending.values.forEach { it.completeExceptionally(gone) }
        }
    }

    /** Asks the client JVM to print its threads into [log], to see where a client hangs. */
    fun dumpThreads() {
        if (!process.isAlive || System.getProperty("os.name").startsWith("Windows")) return
        runCatching {
            ProcessBuilder("kill", "-3", process.pid().toString()).start().waitFor(5, TimeUnit.SECONDS)
            Thread.sleep(1000)
        }
    }

    fun destroy() {
        runCatching { socket.close() }
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    companion object {
        /** Client JVM heap. The client renders a tiny view distance in a small window. */
        private const val HEAP = "-Xmx2G"

        /**
         * Starts a client in [gameDir] and waits until it reached the title screen. Blocks: call it
         * off the main thread.
         */
        /** [active] turns false when the caller gave up, e.g. its test timed out; startup then stops. */
        fun launch(install: ClientInstall, agent: File, java: String, gameDir: File, startupTimeout: Duration, active: () -> Boolean): ClientProcess {
            gameDir.mkdirs()
            writeOptions(File(gameDir, "options.txt"))
            val natives = File(gameDir, "natives")
            val log = File(gameDir, "logs/assayer-client.log").apply { parentFile.mkdirs() }
            val token = UUID.randomUUID().toString()
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                val command = buildList {
                    add(java)
                    add(HEAP)
                    add("--enable-native-access=ALL-UNNAMED")
                    add("-Djava.library.path=${File(natives, "java").absolutePath}")
                    add("-Djna.tmpdir=${File(natives, "jna").absolutePath}")
                    add("-Dorg.lwjgl.system.SharedLibraryExtractPath=${File(natives, "lwjgl").absolutePath}")
                    add("-Dio.netty.native.workdir=${File(natives, "netty").absolutePath}")
                    add("-Dassayer.control=${server.localPort}")
                    add("-Dassayer.token=$token")
                    add("-cp")
                    add((install.classpath + agent).joinToString(File.pathSeparator) { it.absolutePath })
                    add("de.chaoscaot.assayer.client.AgentMain")
                    addAll(listOf("--username", "Assayer", "--version", install.version, "--versionType", "release"))
                    addAll(listOf("--gameDir", gameDir.absolutePath, "--assetsDir", install.assetsDir.absolutePath, "--assetIndex", install.assetIndex))
                    addAll(listOf("--accessToken", "0", "--width", "854", "--height", "480"))
                }
                val builder = ProcessBuilder(command).directory(gameDir).redirectErrorStream(true).redirectOutput(log)
                headless(builder.environment())
                val process = builder.start()
                val socket = try {
                    accept(server, token, process, startupTimeout, log, active)
                } catch (t: Throwable) {
                    process.destroyForcibly()
                    throw t
                }
                return ClientProcess(process, socket, gameDir, log)
            }
        }

        private fun accept(server: ServerSocket, token: String, process: Process, timeout: Duration, log: File, active: () -> Boolean): Socket {
            val deadline = System.nanoTime() + timeout.inWholeNanoseconds
            server.soTimeout = 250
            while (System.nanoTime() < deadline) {
                if (!active()) throw java.util.concurrent.CancellationException("Real client startup was cancelled")
                check(process.isAlive) { "The real client exited during startup (exit code ${process.exitValue()}); its log is $log" }
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                socket.soTimeout = 5_000
                val sent = runCatching { DataInputStream(socket.getInputStream()).readUTF() }.getOrNull()
                socket.soTimeout = 0
                if (sent == token) return socket
                socket.close()
            }
            throw IllegalStateException("The real client did not start within $timeout; its log is $log")
        }

        /**
         * Without a display: SDL's offscreen video driver renders through EGL (Mesa's software
         * renderer where there is no GPU), and OpenAL plays into nothing. Settings the environment
         * already has, for example to watch the client on a desktop, are kept.
         */
        private fun headless(env: MutableMap<String, String>) {
            if (env["SDL_VIDEO_DRIVER"] == null && env["SDL_VIDEODRIVER"] == null) env["SDL_VIDEO_DRIVER"] = "offscreen"
            env.putIfAbsent("SDL_AUDIO_DRIVER", "dummy")
            env.putIfAbsent("ALSOFT_DRIVERS", "null")
        }

        /**
         * Options for a test client: no first-start screens, nothing that pauses or waits for a
         * person, and a small, cheap view. Written once; later edits in the file are kept.
         */
        private fun writeOptions(file: File) {
            if (file.isFile) return
            file.writeText(
                listOf(
                    "onboardAccessibility:false",
                    "skipMultiplayerWarning:true",
                    "joinedFirstServer:true",
                    "tutorialStep:none",
                    "pauseOnLostFocus:false",
                    "renderDistance:2",
                    "simulationDistance:5",
                    "maxFps:30",
                    "narrator:0",
                    "soundCategory_master:0.0",
                    "lang:en_us",
                    // Offscreen rendering goes through EGL; the client would otherwise probe Vulkan first.
                    "preferredGraphicsBackend:\"opengl\"",
                ).joinToString("\n", postfix = "\n"),
            )
        }
    }
}
