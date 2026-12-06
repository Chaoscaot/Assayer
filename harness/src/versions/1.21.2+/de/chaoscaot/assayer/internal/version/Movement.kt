package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket

internal object Movement {
    fun posRot(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, onGround: Boolean): Packet<ServerGamePacketListener> =
        ServerboundMovePlayerPacket.PosRot(x, y, z, yaw, pitch, onGround, false)
}
