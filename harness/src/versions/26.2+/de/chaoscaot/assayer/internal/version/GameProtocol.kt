package de.chaoscaot.assayer.internal.version

import net.minecraft.core.RegistryAccess
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.game.GameProtocols
import net.minecraft.network.protocol.game.ServerGamePacketListener

internal object GameProtocol {
    fun serverbound(registries: RegistryAccess): ProtocolInfo<ServerGamePacketListener> =
        GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries), Context)

    private object Context : GameProtocols.Context {
        override fun hasInfiniteMaterials() = false
        override fun canUseCommandBlocks() = false
    }
}
