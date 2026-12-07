package de.chaoscaot.assayer.internal.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.bukkit.Bukkit
import java.io.File
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes

/**
 * The real clients of one server. A client is started the first time a test asks for one, which
 * takes several seconds (plus a download on the first run on a machine), and goes back to the
 * pool when its player's test ends, so the next test reuses it under another name.
 */
internal class RealClients(private val root: File) {
    private val idle = ArrayDeque<ClientProcess>()
    private val all = CopyOnWriteArrayList<ClientProcess>()
    private var started = 0
    private val agent: File by lazy {
        root.mkdirs()
        File(root, "client-agent.jar").also { target ->
            javaClass.getResourceAsStream(AGENT)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }

    /** A client at the title screen. Call on the main thread; it suspends while a client starts. */
    suspend fun acquire(): ClientProcess {
        while (idle.isNotEmpty()) {
            val client = idle.removeFirst()
            if (client.isAlive) return client
            all -= client
        }
        val agentVersion = agentVersion()
        val serverVersion = Bukkit.getMinecraftVersion()
        check(agentVersion == serverVersion) {
            if (agentVersion == null) "Real clients need the harness of the newest Paper version; this server runs $serverVersion"
            else "Real clients need Paper $agentVersion with this Assayer version; this server runs $serverVersion"
        }
        val gameDir = File(root, "${++started}")
        var client: ClientProcess? = null
        try {
            // A test that times out cancels this while the client starts; the finally still owns it.
            withContext(Dispatchers.IO) {
                val install = ClientInstall.install(cacheDir(), serverVersion) { isActive }
                ensureActive()
                client = ClientProcess.launch(install, agent, java(), gameDir, STARTUP_TIMEOUT) { isActive }.also { all += it }
            }
            client!!.call("ready", timeout = STARTUP_TIMEOUT)
            return client!!.also { client = null }
        } finally {
            client?.let { failed ->
                all -= failed
                withContext(NonCancellable + Dispatchers.IO) {
                    // Shows in the client's log where it was stuck.
                    failed.dumpThreads()
                    failed.destroy()
                }
            }
        }
    }

    /** Takes a client back once its player's test ended; a client that broke is stopped instead. */
    fun release(connection: RealClientConnection, healthy: Boolean) {
        connection.released = true
        val client = connection.process
        if (healthy && client.isAlive) {
            idle += client
        } else {
            all -= client
            Thread({ client.destroy() }, "Assayer real client stop").apply { isDaemon = true }.start()
        }
    }

    fun shutdown() {
        all.forEach { runCatching { it.destroy() } }
        all.clear()
        idle.clear()
    }

    private companion object {
        const val AGENT = "/de/chaoscaot/assayer/internal/client/client-agent.jar"
        val STARTUP_TIMEOUT = 2.minutes

        /** The Minecraft version the agent was compiled against; null in harness builds without it. */
        fun agentVersion(): String? = RealClients::class.java.getResourceAsStream("/de/chaoscaot/assayer/internal/client/client-agent.properties")
            ?.use { Properties().apply { load(it) }.getProperty("minecraftVersion") }

        /** Next to Paper's bundler cache (see ServerLaunch), or in the server directory if there is none. */
        fun cacheDir(): File = System.getProperty("assayer.clientCache")?.let(::File)
            ?: File(Bukkit.getWorldContainer(), "real-clients/cache")

        /** The client runs on the server's JVM, which is new enough for the same Minecraft version. */
        fun java(): String = ProcessHandle.current().info().command().orElse("java")
    }
}
