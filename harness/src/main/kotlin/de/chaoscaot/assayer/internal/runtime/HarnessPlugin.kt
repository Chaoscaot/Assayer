package de.chaoscaot.assayer.internal.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bukkit.plugin.java.JavaPlugin
import java.net.InetAddress
import java.net.Socket
import java.util.logging.Level

/**
 * The plugin the engine installs next to the plugin under test. It connects back to the engine,
 * runs the specs it hands out once the server has finished starting, then shuts down.
 */
class HarnessPlugin : JavaPlugin() {
    private var channel: RuntimeChannel? = null

    override fun onLoad() {
        // A test JVM that was killed can't stop its server, so the server stops itself. Until it
        // has, ServerSlot keeps other runs out of its directory. onLoad runs before the worlds load.
        System.getProperty("assayer.enginePid")?.toLongOrNull()?.let { pid ->
            val engine = ProcessHandle.of(pid)
            if (engine.isEmpty) Runtime.getRuntime().halt(1)
            engine.get().onExit().thenRun {
                // Shut down normally, so the world and plugin data are saved; halt if that hangs.
                Thread({
                    Thread.sleep(ORPHAN_SHUTDOWN_MILLIS)
                    Runtime.getRuntime().halt(1)
                }, "assayer-orphan-halt").apply { isDaemon = true }.start()
                server.shutdown()
            }
        }
    }

    override fun onEnable() {
        val runtime = HarnessRuntime(this)
        HarnessRuntime.install(runtime)
        val port = System.getProperty("assayer.port")?.toIntOrNull()
        if (port == null) {
            logger.warning("assayer.port is not set; the harness is idle. Start the server through the Assayer Gradle plugin.")
            return
        }
        val channel = RuntimeChannel(Socket(InetAddress.getLoopbackAddress(), port)).also { this.channel = it }
        channel.hello()
        val errors = ServerErrorCapture().apply { install(this@HarnessPlugin) }
        // Scheduled tasks start running once the server has finished loading worlds.
        server.scheduler.runTask(this, Runnable {
            CoroutineScope(runtime.dispatcher + SupervisorJob()).launch {
                var restarting = false
                try {
                    TestRunner(runtime, channel, errors).run()?.let { resume ->
                        // The engine starts the next server once this one has shut down.
                        channel.restart(resume)
                        restarting = true
                    }
                } catch (t: Throwable) {
                    logger.log(Level.SEVERE, "Test run crashed", t)
                } finally {
                    // The engine may be gone already; the server must stop either way.
                    try {
                        if (!restarting) channel.done()
                    } catch (_: Throwable) {
                    }
                    server.shutdown()
                }
            }
        })
    }

    override fun onDisable() {
        runCatching { HarnessRuntime.current.realClients.shutdown() }
        channel?.close()
    }

    private companion object {
        /** Room for a slow save; a shutdown that takes longer is stuck, e.g. on a blocked main thread. */
        const val ORPHAN_SHUTDOWN_MILLIS = 60_000L
    }
}
