package de.maxsp.assayer.internal.runtime

import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Collects errors logged with a throwable while a test runs, e.g. "Could not pass event" from a
 * listener or an exception in a scheduled task. Bukkit swallows these, so without this a broken
 * listener would let the test pass.
 */
internal class ServerErrorCapture : AbstractAppender("AssayerErrorCapture", null, null, true, Property.EMPTY_ARRAY) {
    private val errors = CopyOnWriteArrayList<Pair<String, Throwable>>()

    @Volatile var active = false

    override fun append(event: LogEvent) {
        if (!active) return
        val thrown = event.thrown ?: return
        if (!event.level.isMoreSpecificThan(Level.ERROR)) return
        errors += event.message.formattedMessage to thrown
    }

    fun drain(): List<Pair<String, Throwable>> = errors.toList().also { errors.clear() }

    fun install() {
        start()
        (LogManager.getRootLogger() as Logger).addAppender(this)
    }
}

/** Thrown when a test passed but the server logged an uncaught exception during it. */
internal class ServerErrorException(message: String, cause: Throwable) : AssertionError(message, cause)
