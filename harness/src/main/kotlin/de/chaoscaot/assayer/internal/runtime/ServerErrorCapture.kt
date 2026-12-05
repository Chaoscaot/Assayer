package de.chaoscaot.assayer.internal.runtime

import com.destroystokyo.paper.event.server.ServerExceptionEvent
import com.destroystokyo.paper.exception.ServerSchedulerException
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Collects uncaught exceptions that the server swallows while a test runs, so that a broken
 * listener or task does not let the test pass. Two sources:
 * - errors logged with a throwable, e.g. "Could not pass event" from a listener;
 * - exceptions thrown by synchronous Bukkit scheduler tasks. Paper logs these only at WARN, so the
 *   log filter misses them; they are taken from the [ServerSchedulerException] Paper reports.
 *   Async tasks and Paper's region/entity schedulers report no such event and are not caught.
 */
internal class ServerErrorCapture :
    AbstractAppender("AssayerErrorCapture", null, null, true, Property.EMPTY_ARRAY),
    Listener {
    private val errors = CopyOnWriteArrayList<Pair<String, Throwable>>()

    @Volatile var active = false

    override fun append(event: LogEvent) {
        if (!active) return
        val thrown = event.thrown ?: return
        if (!event.level.isMoreSpecificThan(Level.ERROR)) return
        errors += event.message.formattedMessage to thrown
    }

    @EventHandler
    fun onServerException(event: ServerExceptionEvent) {
        if (!active) return
        val exception = event.exception as? ServerSchedulerException ?: return
        errors += exception.message.orEmpty() to (exception.cause ?: exception)
    }

    fun drain(): List<Pair<String, Throwable>> = errors.toList().also { errors.clear() }

    fun install(plugin: Plugin) {
        start()
        (LogManager.getRootLogger() as Logger).addAppender(this)
        plugin.server.pluginManager.registerEvents(this, plugin)
    }
}

/** Thrown when a test passed but the server logged an uncaught exception during it. */
internal class ServerErrorException(message: String, cause: Throwable) : AssertionError(message, cause)
