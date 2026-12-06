package de.chaoscaot.assayer.internal.version

import io.papermc.paper.adventure.PaperAdventure
import net.kyori.adventure.text.format.NamedTextColor
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.world.scores.DisplaySlot

internal object Teams {
    fun parameters(p: ClientboundSetPlayerTeamPacket.Parameters) =
        // A team without a color sends ChatFormatting.RESET, which isn't a color Adventure can convert.
        TeamParameters(p.displayName, p.playerPrefix, p.playerSuffix, p.color.takeIf { it.isColor }?.let { PaperAdventure.asAdventure(it) as? NamedTextColor })

    /** The sidebar slot for viewers on a team of [color]. */
    fun sidebarSlot(color: NamedTextColor): DisplaySlot? = PaperAdventure.asVanilla(color)?.let(DisplaySlot::teamColorToSlot)
}
