package de.chaoscaot.assayer.internal.runtime

import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager

/**
 * Runs the server's ticks back to back while a test waits for ticks (`fastForwardTicks`).
 *
 * Only the pause between ticks shrinks: the game loop reads the tick length from
 * [TickRateManager.nanosecondsPerTick] before every tick. The tick rate itself stays at 20, so
 * plugins still read 20 TPS, and players get no ticking-state packet, which
 * `ServerTickRateManager.setTickRate` would send them.
 */
internal object FastTicks {
    private val enabled = System.getProperty("assayer.fastForwardTicks").toBoolean()
    private val nanosPerTick = TickRateManager::class.java.getDeclaredField("nanosecondsPerTick").apply { isAccessible = true }
    private var depth = 0
    private var saved = 0L

    /** Runs [block] with fast ticks; nested calls share one fast period. Main thread only. */
    inline fun <T> during(block: () -> T): T {
        start()
        try {
            return block()
        } finally {
            stop()
        }
    }

    fun start() {
        if (!enabled || depth++ > 0) return
        val ticks = MinecraftServer.getServer().tickRateManager()
        saved = ticks.nanosecondsPerTick()
        nanosPerTick.setLong(ticks, FAST_NANOS)
    }

    fun stop() {
        if (!enabled || --depth > 0) return
        val ticks = MinecraftServer.getServer().tickRateManager()
        // A plugin or test that set its own tick rate meanwhile keeps it.
        if (ticks.nanosecondsPerTick() == FAST_NANOS) nanosPerTick.setLong(ticks, saved)
    }

    /** Up to 1000 ticks a second, leaving the server time for its queued tasks between ticks. */
    private const val FAST_NANOS = 1_000_000L
}
