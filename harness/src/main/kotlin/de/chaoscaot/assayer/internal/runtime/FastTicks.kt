package de.chaoscaot.assayer.internal.runtime

import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager

/**
 * Runs the server's ticks back to back while a test waits for ticks (`fastForwardTicks`).
 *
 * Only the pause between ticks shrinks: the game loop reads the tick length from
 * [TickRateManager.nanosecondsPerTick]. The configured tick rate stays at 20, so plugins still
 * read 20 from the tick manager (`Bukkit.getTPS()` measures real spacing and goes above 20), and
 * players get no ticking-state packet, which `ServerTickRateManager.setTickRate` would send them.
 */
internal object FastTicks {
    private val enabled = System.getProperty("assayer.fastForwardTicks").toBoolean()
    private val access by lazy { Access() }
    private var depth = 0
    private var savedNanos = 0L
    private var savedRate = 0f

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
        savedNanos = ticks.nanosecondsPerTick()
        savedRate = ticks.tickrate()
        access.setTickLength(FAST_NANOS)
    }

    fun stop() {
        if (!enabled || --depth > 0) return
        val ticks = MinecraftServer.getServer().tickRateManager()
        // A plugin or test that set its own tick rate meanwhile keeps it.
        if (ticks.nanosecondsPerTick() == FAST_NANOS && ticks.tickrate() == savedRate) access.setTickLength(savedNanos)
    }

    /**
     * Paper fixes the next tick's deadline when a tick starts, before the test code in it runs.
     * Changing only the tick length would make the first tick of a wait still take 50 ms and the
     * tick after it come 1 ms later, so the deadline is moved too: the current tick's period
     * restarts at its start time and the next tick is due one new tick length later.
     */
    private class Access {
        private val server = MinecraftServer.getServer()
        private val nanosPerTick = field(TickRateManager::class.java, "nanosecondsPerTick")
        private val schedule = field(MinecraftServer::class.java, "tickSchedule").get(server)
        private val setLastPeriod = schedule.javaClass.getMethod("setLastPeriod", Long::class.javaPrimitiveType)
        private val currentTickStart = field(MinecraftServer::class.java, "currentTickStart")
        private val nextTickTime = field(MinecraftServer::class.java, "nextTickTimeNanos")

        fun setTickLength(nanos: Long) {
            nanosPerTick.setLong(server.tickRateManager(), nanos)
            val tickStart = currentTickStart.getLong(server)
            setLastPeriod.invoke(schedule, tickStart)
            nextTickTime.setLong(server, tickStart + nanos)
        }

        private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
    }

    /** Up to 1000 ticks a second, leaving the server time for its queued tasks between ticks. */
    private const val FAST_NANOS = 1_000_000L
}
