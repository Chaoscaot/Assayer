package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.Vec3
import org.bukkit.entity.Entity

internal object EntityInteractions {
    @Suppress("UNUSED_PARAMETER")
    fun interact(entity: Entity, hand: InteractionHand, offset: Vec3, sneaking: Boolean, player: ServerPlayer): List<Packet<ServerGamePacketListener>> =
        listOf(ServerboundInteractPacket(entity.entityId, hand, offset, sneaking))

    @Suppress("UNUSED_PARAMETER")
    fun attack(entity: Entity, sneaking: Boolean): Packet<ServerGamePacketListener> = ServerboundAttackPacket(entity.entityId)
}
