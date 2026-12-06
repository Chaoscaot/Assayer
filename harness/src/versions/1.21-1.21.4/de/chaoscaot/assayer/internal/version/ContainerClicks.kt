package de.chaoscaot.assayer.internal.version

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerGamePacketListener
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack

internal object ContainerClicks {
    fun click(menu: AbstractContainerMenu, slot: Int, button: Int, input: ClickInput): Packet<ServerGamePacketListener> =
        ServerboundContainerClickPacket(
            menu.containerId, menu.stateId, slot, button, ClickType.valueOf(input.name), ItemStack.EMPTY, Int2ObjectOpenHashMap(),
        )
}
