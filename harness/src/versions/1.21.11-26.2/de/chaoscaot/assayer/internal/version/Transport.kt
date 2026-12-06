package de.chaoscaot.assayer.internal.version

import net.minecraft.network.Connection
import net.minecraft.server.MinecraftServer
import net.minecraft.server.network.EventLoopGroupHolder
import java.net.InetSocketAddress
import java.net.SocketAddress

/**
 * Harness clients connect over loopback TCP to the server's own port. Before 26.3, Paper's
 * pre-login code casts the raw channel address to an InetSocketAddress, which an in-memory channel
 * can't provide. Connections from 127.0.0.1 skip Bukkit's connection throttle.
 */
internal object Transport {
    const val IN_MEMORY = false

    fun serverAddress(server: MinecraftServer): SocketAddress = tcpServerAddress(server)

    fun connect(address: SocketAddress): Connection =
        Connection.connectToServer(address as InetSocketAddress, EventLoopGroupHolder.remote(false), null)
}
