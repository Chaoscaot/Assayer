package de.chaoscaot.assayer.internal.version

import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager

/**
 * Changes the tick length of the running game loop (see FastTicks). The loop sets the next tick's
 * deadline, `nextTickTimeNanos`, to the current tick's scheduled start plus the tick length when
 * the tick starts, before the test code in it runs. So the deadline is moved by the difference too:
 * the next tick is due one new tick length after the current tick's start.
 */
internal class TickLoop {
    private val server = MinecraftServer.getServer()
    private val nanosPerTick = field(TickRateManager::class.java, "nanosecondsPerTick")
    private val nextTickTime = field(MinecraftServer::class.java, "nextTickTimeNanos")
    private val delayedTasksDeadline = field(MinecraftServer::class.java, "delayedTasksMaxNextTickTimeNanos")

    fun setTickLength(nanos: Long) {
        val ticks = server.tickRateManager()
        val deadline = nextTickTime.getLong(server) - nanosPerTick.getLong(ticks) + nanos
        nextTickTime.setLong(server, deadline)
        // Queued tasks may run until this deadline before the next tick; keep it no later.
        if (delayedTasksDeadline.getLong(server) > deadline) delayedTasksDeadline.setLong(server, deadline)
        // Last, so a failure above leaves the tick length as it was.
        nanosPerTick.setLong(ticks, nanos)
    }

    fun restoreTickLength(nanos: Long) = nanosPerTick.setLong(server.tickRateManager(), nanos)

    private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
}
