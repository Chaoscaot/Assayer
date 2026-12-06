package de.chaoscaot.assayer.internal.version

import io.papermc.paper.adventure.PaperAdventure
import net.kyori.adventure.text.format.NamedTextColor
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.world.scores.DisplaySlot

internal object Teams {
    fun parameters(p: ClientboundSetPlayerTeamPacket.Parameters) =
        TeamParameters(p.displayName(), p.playerPrefix(), p.playerSuffix(), p.color().orElse(null)?.let(PaperAdventure::asAdventure))

    /** The sidebar slot for viewers on a team of [color]. */
    fun sidebarSlot(color: NamedTextColor): DisplaySlot? = PaperAdventure.asVanilla(color)?.displaySlot()
}
