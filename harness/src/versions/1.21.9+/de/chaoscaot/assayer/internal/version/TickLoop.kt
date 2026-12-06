package de.chaoscaot.assayer.internal.version

import net.minecraft.server.MinecraftServer
import net.minecraft.world.TickRateManager

/**
 * Changes the tick length of the running game loop (see FastTicks). Paper fixes the next tick's
 * deadline when a tick starts, before the test code in it runs. Changing only the tick length would
 * make the first tick of a wait still take 50 ms and the tick after it come 1 ms later, so the
 * deadline is moved too: the current tick's period restarts at its start time and the next tick is
 * due one new tick length later. A wait that starts between ticks, not inside one, still gets one
 * tick at the old spacing: the loop has already read the deadline for its pause.
 */
internal class TickLoop {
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
