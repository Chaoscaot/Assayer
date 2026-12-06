package de.chaoscaot.assayer.internal.version

import de.chaoscaot.assayer.ReceivedParticle
import io.papermc.paper.adventure.PaperAdventure
import net.kyori.adventure.text.Component
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket
import org.bukkit.util.Vector

internal object ReceivedPackets {
    fun chatText(packet: ClientboundPlayerChatPacket): Component =
        packet.unsignedContent().orElse(null)?.let(PaperAdventure::asAdventure) ?: Component.text(packet.body().content())

    fun particle(packet: ClientboundLevelParticlesPacket): ReceivedParticle? {
        val key = BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle().type) ?: return null
        return ReceivedParticle(
            PaperAdventure.asAdventure(key),
            Vector(packet.x(), packet.y(), packet.z()),
            Vector(packet.xDist().toDouble(), packet.yDist().toDouble(), packet.zDist().toDouble()),
            packet.xMaxSpeed(),
            packet.count(),
            packet.overrideLimiter(),
        )
    }
}
