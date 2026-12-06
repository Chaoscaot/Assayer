package de.chaoscaot.assayer.internal.runtime

import de.chaoscaot.assayer.internal.engine.HarnessLine
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import java.util.concurrent.atomic.AtomicInteger

/**
 * Collects what the real console prints while [block] runs on the current thread.
 *
 * The console sender and vanilla command feedback have no message hook; both end up as log lines.
 * Messages to the console sender are logged through the root logger. Vanilla feedback is logged
 * through `MinecraftServer`'s logger. From 26.3 on it has a `System chat: ` prefix and that logger's
 * other lines are not feedback; before 26.3 it logs the bare text, so every line of that logger counts.
 * `System.out`/`System.err` (also redirected to the root logger) and other loggers (a plugin's own
 * logger) are not feedback. The text is plain; ANSI codes are stripped in case colours are on.
 */
internal fun <T> captureConsole(block: () -> T): Pair<T, List<String>> {
    val thread = Thread.currentThread()
    val lines = mutableListOf<String>()
    val appender = object : AbstractAppender("assayer-console-${captures.incrementAndGet()}", null, null, true, Property.EMPTY_ARRAY) {
        override fun append(event: LogEvent) {
            if (Thread.currentThread() !== thread || event.loggerFqcn == PRINT_STREAM) return
            val text = event.message.formattedMessage.replace(ANSI, "")
            when (event.loggerName) {
                CONSOLE_SENDER_LOGGER -> lines += text
                SERVER_LOGGER -> if (text.startsWith(SYSTEM_CHAT)) lines += text.removePrefix(SYSTEM_CHAT)
            }
        }
    }
    appender.start()
    // The root LoggerConfig calls its own appenders synchronously; only Paper's file and terminal
    // output go through the Async appender.
    val root = (LogManager.getRootLogger() as Logger).get()
    root.addAppender(appender, Level.ALL, null)
    try {
        return block() to lines
    } finally {
        // Not stopped: another thread may still hold it in a snapshot of the appender list.
        root.removeAppender(appender.name)
    }
}

/** Numbers the appenders, so a nested capture doesn't replace the outer one. */
private val captures = AtomicInteger()

/** `TerminalConsoleCommandSender` logs through the root logger. */
private const val CONSOLE_SENDER_LOGGER = ""

/** `MinecraftServer.sendSystemMessage`, the console's vanilla command feedback. */
private const val SERVER_LOGGER = "net.minecraft.server.MinecraftServer"
private val SYSTEM_CHAT = if (HarnessLine.compareVersions(org.bukkit.Bukkit.getMinecraftVersion(), "26.3") >= 0) "System chat: " else ""

/** Paper redirects `System.out` and `System.err` through these streams. */
private val PRINT_STREAM = org.apache.logging.log4j.io.LoggerPrintStream::class.java.name
private val ANSI = Regex("\u001B\\[[;\\d]*m")
