package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket

internal object Teleports {
    fun reply(packet: ClientboundPlayerPositionPacket): Packet<ServerGamePacketListener> {
        val change = packet.change()
        val pos = change.position()
        return ServerboundAcceptTeleportationPacket(packet.id(), pos.x, pos.y, pos.z, change.yRot(), change.xRot())
    }
}
