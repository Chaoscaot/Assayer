package de.chaoscaot.assayer.internal.version

import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket
import net.minecraft.server.level.ClientInformation
import net.minecraft.server.level.ParticleStatus
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.player.ChatVisiblity

internal object Login {
    fun isFinished(packet: Any) = packet is ClientboundLoginFinishedPacket

    fun clientInformation(locale: String, viewDistance: Int) =
        ClientInformation(locale, viewDistance, ChatVisiblity.FULL, true, 0x7F, HumanoidArm.RIGHT, false, true, ParticleStatus.ALL)
}
