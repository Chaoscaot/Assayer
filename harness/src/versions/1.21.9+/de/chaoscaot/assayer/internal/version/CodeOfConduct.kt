package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.configuration.ClientboundCodeOfConductPacket
import net.minecraft.network.protocol.configuration.ServerboundAcceptCodeOfConductPacket

internal object CodeOfConduct {
    /** Accepts the server's code of conduct, like a player clicking through it. */
    fun reply(packet: Any): Packet<*>? = if (packet is ClientboundCodeOfConductPacket) ServerboundAcceptCodeOfConductPacket.INSTANCE else null
}
