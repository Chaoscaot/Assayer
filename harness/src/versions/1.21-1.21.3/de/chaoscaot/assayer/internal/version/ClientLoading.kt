package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.server.level.ServerPlayer

/**
 * Before 1.21.4 the client does not report a loaded world. Instead, a player counts as loaded once
 * the server ticked it: join() resumes inside the PlayerJoinEvent, and the plugin's own join
 * listeners must run before the test goes on, as they do on later versions while the server waits
 * for the client.
 */
internal object ClientLoading {
    fun loadedPacket(): Packet<ServerGamePacketListener>? = null

    fun hasLoaded(player: ServerPlayer) = player.tickCount > 0
}
