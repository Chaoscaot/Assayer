package de.chaoscaot.assayer.internal.version

import de.chaoscaot.assayer.internal.engine.HarnessLine
import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager
import org.bukkit.Bukkit

/**
 * Changes the tick length of the running game loop (see FastTicks). The loop fixes the next tick's
 * deadline when a tick starts, before the test code in it runs, so the deadline is moved too: the
 * next tick is due one new tick length after the current tick's start. Without that the first tick
 * of a wait would still take 50 ms. A wait that starts between ticks, not inside one, still gets one
 * tick at the old spacing: the loop has already read the deadline for its pause.
 *
 * Paper keeps a `tickSchedule` from 1.21.9 on, whose period restarts at the tick's start. Before,
 * the deadline is shifted by the change in tick length, and the deadline for queued tasks that run
 * before the next tick is kept no later than it.
 */
internal class TickLoop {
    private val server = MinecraftServer.getServer()
    private val nanosPerTick = field(TickRateManager::class.java, "nanosecondsPerTick")
    private val nextTickTime = field(MinecraftServer::class.java, "nextTickTimeNanos")
    /** By version, so a field a newer Paper renamed fails here instead of picking the old algorithm. */
    private val setTickStart: (Long) -> Long = if (HarnessLine.compareVersions(Bukkit.getMinecraftVersion(), "1.21.9") >= 0) {
        val schedule = field(MinecraftServer::class.java, "tickSchedule").get(server)
        val setLastPeriod = schedule.javaClass.getMethod("setLastPeriod", Long::class.javaPrimitiveType)
        val currentTickStart = field(MinecraftServer::class.java, "currentTickStart");
        { nanos ->
            val tickStart = currentTickStart.getLong(server)
            setLastPeriod.invoke(schedule, tickStart)
            tickStart + nanos
        }
    } else {
        val delayedTasksDeadline = field(MinecraftServer::class.java, "delayedTasksMaxNextTickTimeNanos");
        { nanos ->
            val deadline = nextTickTime.getLong(server) - nanosPerTick.getLong(server.tickRateManager()) + nanos
            if (delayedTasksDeadline.getLong(server) > deadline) delayedTasksDeadline.setLong(server, deadline)
            deadline
        }
    }

    fun setTickLength(nanos: Long) {
        nextTickTime.setLong(server, setTickStart(nanos))
        // Last, so a failure above leaves the tick length as it was.
        nanosPerTick.setLong(server.tickRateManager(), nanos)
    }

    fun restoreTickLength(nanos: Long) = nanosPerTick.setLong(server.tickRateManager(), nanos)

    private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
}
