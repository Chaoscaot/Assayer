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
 * receives the selected tests, runs them once the server has finished starting, then shuts down.
 */
class HarnessPlugin : JavaPlugin() {
    private var channel: RuntimeChannel? = null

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
        val specs = channel.readRun()
        val errors = ServerErrorCapture().apply { install(this@HarnessPlugin) }
        // Scheduled tasks start running once the server has finished loading worlds.
        server.scheduler.runTask(this, Runnable {
            CoroutineScope(runtime.dispatcher + SupervisorJob()).launch {
                try {
                    TestRunner(runtime, channel, errors).run(specs)
                } catch (t: Throwable) {
                    logger.log(Level.SEVERE, "Test run crashed", t)
                } finally {
                    channel.done()
                    server.shutdown()
                }
            }
        })
    }

    override fun onDisable() {
        channel?.close()
    }
}
