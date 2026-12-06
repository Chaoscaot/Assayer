package de.chaoscaot.assayer.internal.runtime

import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager
import org.bukkit.Bukkit
import java.util.logging.Level

/**
 * Runs the server's ticks back to back while a test waits for ticks (`fastForwardTicks`).
 *
 * Only the pause between ticks shrinks: the game loop reads the tick length from
 * [TickRateManager.nanosecondsPerTick]. The configured tick rate stays at 20, so plugins still
 * read 20 from the tick manager (`Bukkit.getTPS()` measures real spacing and goes above 20), and
 * players get no ticking-state packet, which `ServerTickRateManager.setTickRate` would send them.
 *
 * Ticks run fast while at least one [fast] block and no [normal] block is open. Only the main
 * thread changes the speed; the server loop reads these fields without a lock.
 */
internal object FastTicks {
    private var enabled = System.getProperty("assayer.fastForwardTicks").toBoolean()
    private val access by lazy { Access() }
    private var fastDepth = 0
    private var normalDepth = 0
    private var active = false
    /** Bumped by [reset], so a block left open by an earlier test doesn't close a later one's. */
    private var generation = 0
    private var savedNanos = 0L
    private var savedRate = 0f

    /** Runs [block] with fast ticks; used by the waits tests call. */
    inline fun <T> fast(block: () -> T): T {
        val token = enter(fast = true)
        try {
            return block()
        } finally {
            leave(fast = true, token)
        }
    }

    /**
     * Runs [block] at normal speed even inside a fast wait: for the harness's waits on the fake
     * client, which Paper times out after a number of ticks, and for tick measurements.
     */
    inline fun <T> normal(block: () -> T): T {
        val token = enter(fast = false)
        try {
            return block()
        } finally {
            leave(fast = false, token)
        }
    }

    /** Returns a token for [leave], or -1 when nothing changed (option off, or not the main thread). */
    fun enter(fast: Boolean): Int {
        if (!enabled || !Bukkit.isPrimaryThread()) return -1
        if (fast) fastDepth++ else normalDepth++
        update()
        return generation
    }

    fun leave(fast: Boolean, token: Int) {
        // Off the main thread (a block run inline at shutdown) the count stays for reset() to clear.
        if (token != generation || !Bukkit.isPrimaryThread()) return
        if (fast) fastDepth-- else normalDepth--
        update()
    }

    /** Called after each test: a coroutine that outlived its test must not keep ticks fast. */
    fun reset() {
        if (fastDepth == 0 && normalDepth == 0) return
        Bukkit.getLogger().warning("Assayer: a wait outlived its test; ticks run at normal speed again")
        fastDepth = 0
        normalDepth = 0
        generation++
        update()
    }

    private fun update() {
        val wanted = fastDepth > 0 && normalDepth == 0
        if (wanted == active) return
        val ticks = MinecraftServer.getServer().tickRateManager()
        try {
            if (wanted) {
                savedNanos = ticks.nanosecondsPerTick()
                savedRate = ticks.tickrate()
                access.setTickLength(FAST_NANOS)
            } else if (ticks.nanosecondsPerTick() == FAST_NANOS && ticks.tickrate() == savedRate) {
                // A plugin or test that set its own tick rate meanwhile keeps it.
                access.setTickLength(savedNanos)
            }
            active = wanted
        } catch (e: Throwable) {
            // Server internals changed: run every wait at normal speed rather than fail tests.
            if (ticks.nanosecondsPerTick() == FAST_NANOS && ticks.tickrate() == savedRate) runCatching { access.restoreTickLength(savedNanos) }
            enabled = false
            active = false
            Bukkit.getLogger().log(Level.WARNING, "Assayer: fastForwardTicks is not supported by this server, ticks run at normal speed", e)
        }
    }

    /**
     * Paper fixes the next tick's deadline when a tick starts, before the test code in it runs.
     * Changing only the tick length would make the first tick of a wait still take 50 ms and the
     * tick after it come 1 ms later, so the deadline is moved too: the current tick's period
     * restarts at its start time and the next tick is due one new tick length later. A wait that
     * starts between ticks, not inside one, still gets one tick at the old spacing: the loop has
     * already read the deadline for its pause.
     */
    private class Access {
        private val server = MinecraftServer.getServer()
        private val nanosPerTick = field(TickRateManager::class.java, "nanosecondsPerTick")
        private val schedule = field(MinecraftServer::class.java, "tickSchedule").get(server)
        private val setLastPeriod = schedule.javaClass.getMethod("setLastPeriod", Long::class.javaPrimitiveType)
        private val currentTickStart = field(MinecraftServer::class.java, "currentTickStart")
        private val nextTickTime = field(MinecraftServer::class.java, "nextTickTimeNanos")

        fun setTickLength(nanos: Long) {
            val tickStart = currentTickStart.getLong(server)
            setLastPeriod.invoke(schedule, tickStart)
            nextTickTime.setLong(server, tickStart + nanos)
            // Last, so a failure above leaves the tick length as it was.
            nanosPerTick.setLong(server.tickRateManager(), nanos)
        }

        fun restoreTickLength(nanos: Long) = nanosPerTick.setLong(server.tickRateManager(), nanos)

        private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
    }

    /** Up to 1000 ticks a second, leaving the server time for its queued tasks between ticks. */
    private const val FAST_NANOS = 1_000_000L
}
