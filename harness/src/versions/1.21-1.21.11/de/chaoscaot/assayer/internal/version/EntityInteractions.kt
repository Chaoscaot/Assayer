package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import org.bukkit.craftbukkit.entity.CraftEntity
import org.bukkit.entity.Entity

internal object EntityInteractions {
    /**
     * Like a vanilla client: "interact at" the hit position, then "interact", which it sends when the
     * first was not consumed. Bukkit fires PlayerInteractAtEntityEvent for the first and
     * PlayerInteractEntityEvent for the second. Only armor stands consume the first, unless they are
     * markers or the item in hand is a name tag (ArmorStand.interactAt on the client); a spectator's
     * client always sends both.
     */
    fun interact(entity: Entity, hand: InteractionHand, offset: Vec3, sneaking: Boolean, player: ServerPlayer): List<Packet<ServerGamePacketListener>> {
        val handle = (entity as CraftEntity).handle
        val interactAt = ServerboundInteractPacket.createInteractionPacket(handle, sneaking, hand, offset)
        val consumed = handle is ArmorStand && !handle.isMarker && !player.getItemInHand(hand).`is`(Items.NAME_TAG) && !player.isSpectator
        return if (consumed) listOf(interactAt) else listOf(interactAt, ServerboundInteractPacket.createInteractionPacket(handle, sneaking, hand))
    }

    fun attack(entity: Entity, sneaking: Boolean): Packet<ServerGamePacketListener> =
        ServerboundInteractPacket.createAttackPacket((entity as CraftEntity).handle, sneaking)
}
