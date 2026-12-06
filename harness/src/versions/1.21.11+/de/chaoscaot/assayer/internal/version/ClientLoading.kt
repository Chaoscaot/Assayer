package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket
import net.minecraft.server.level.ServerPlayer

internal object ClientLoading {
    fun loadedPacket(): Packet<ServerGamePacketListener> = ServerboundPlayerLoadedPacket()

    fun hasLoaded(player: ServerPlayer) = player.connection.hasClientLoaded()
}
