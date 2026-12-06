package de.chaoscaot.assayer.internal.version

import net.minecraft.network.Connection
import net.minecraft.server.MinecraftServer
import java.net.SocketAddress

/** Harness clients connect through an in-memory Netty channel, without a socket. */
internal object Transport {
    const val IN_MEMORY = true

    fun serverAddress(server: MinecraftServer): SocketAddress = server.connection.startMemoryChannel()

    fun connect(address: SocketAddress): Connection = Connection.connectToLocalServer(address)
}
