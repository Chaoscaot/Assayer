package de.chaoscaot.assayer.internal.version

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.network.HashedStack
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput

internal object ContainerClicks {
    fun click(menu: AbstractContainerMenu, slot: Int, button: Int, input: ClickInput): Packet<ServerGamePacketListener> =
        ServerboundContainerClickPacket(
            menu.containerId, menu.stateId, slot.toShort(), button.toByte(), ContainerInput.valueOf(input.name),
            Int2ObjectOpenHashMap(), HashedStack.EMPTY,
        )
}
