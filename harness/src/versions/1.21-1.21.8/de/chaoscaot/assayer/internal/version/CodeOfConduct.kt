package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.Packet

/** Servers before 1.21.9 send no code of conduct. */
internal object CodeOfConduct {
    fun reply(packet: Any): Packet<*>? = null
}
