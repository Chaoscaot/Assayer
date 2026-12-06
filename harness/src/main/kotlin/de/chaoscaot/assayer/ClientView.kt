package de.chaoscaot.assayer

import io.papermc.paper.adventure.PaperAdventure
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.numbers.NumberFormat
import net.minecraft.network.chat.numbers.StyledFormat
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundResetScorePacket
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.network.protocol.game.ClientboundSetScorePacket
import net.minecraft.network.protocol.game.ClientboundTabListPacket
import net.minecraft.world.BossEvent
import org.bukkit.craftbukkit.scoreboard.CraftScoreboardTranslations
import org.bukkit.entity.Player
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.util.Vector
import java.util.UUID
import net.minecraft.network.chat.Component as NmsComponent
import net.minecraft.world.scores.DisplaySlot as NmsDisplaySlot

/*
 * Typed views of what a harness client received, built from its packets so tests need no server
 * internals. "Client*" types are what the client shows right now (replayed from the packets since
 * joining or the last configuration phase; `clearReceived()` does not reset them). "Received*"
 * types are a history since the last `clearReceived()`, oldest first.
 */

/** A boss bar the client currently shows. */
data class ClientBossBar(
    val id: UUID,
    val name: Component,
    val progress: Float,
    val color: BossBar.Color,
    val overlay: BossBar.Overlay,
    val flags: Set<BossBar.Flag>,
)

/** Boss bars the client currently shows, top to bottom. Works for Adventure and Bukkit boss bars. */
suspend fun Player.bossBars(): List<ClientBossBar> {
    val bars = LinkedHashMap<UUID, ClientBossBar>()
    val handler = object : ClientboundBossEventPacket.Handler {
        override fun add(
            id: UUID, name: NmsComponent, progress: Float, color: BossEvent.BossBarColor,
            overlay: BossEvent.BossBarOverlay, darkenScreen: Boolean, playMusic: Boolean, createWorldFog: Boolean,
        ) {
            bars[id] = ClientBossBar(
                id, PaperAdventure.asAdventure(name), progress, PaperAdventure.asAdventure(color),
                PaperAdventure.asAdventure(overlay), bossFlags(darkenScreen, playMusic, createWorldFog),
            )
        }

        override fun remove(id: UUID) {
            bars.remove(id)
        }

        override fun updateProgress(id: UUID, progress: Float) = update(id) { it.copy(progress = progress) }

        override fun updateName(id: UUID, name: NmsComponent) = update(id) { it.copy(name = PaperAdventure.asAdventure(name)) }

        override fun updateStyle(id: UUID, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay) =
            update(id) { it.copy(color = PaperAdventure.asAdventure(color), overlay = PaperAdventure.asAdventure(overlay)) }

        override fun updateProperties(id: UUID, darkenScreen: Boolean, playMusic: Boolean, createWorldFog: Boolean) =
            update(id) { it.copy(flags = bossFlags(darkenScreen, playMusic, createWorldFog)) }

        private fun update(id: UUID, change: (ClientBossBar) -> ClientBossBar) {
            bars.computeIfPresent(id) { _, bar -> change(bar) }
        }
    }
    shownStatePackets().forEach { if (it is ClientboundBossEventPacket) it.dispatch(handler) }
    return bars.values.toList()
}

private fun bossFlags(darkenScreen: Boolean, playMusic: Boolean, createWorldFog: Boolean): Set<BossBar.Flag> = buildSet {
    if (darkenScreen) add(BossBar.Flag.DARKEN_SCREEN)
    if (playMusic) add(BossBar.Flag.PLAY_BOSS_MUSIC)
    if (createWorldFog) add(BossBar.Flag.CREATE_WORLD_FOG)
}

// ---- scoreboard ----

/** A score as the client knows it. [display] replaces the owner's name in the sidebar if set. */
data class ClientScore(val value: Int, val display: Component?)

/** An objective the client knows, with its scores by owner (player name or entry). */
data class ClientObjective(val name: String, val displayName: Component, val scores: Map<String, ClientScore>)

/** A team the client knows. [entries] are player names or scoreboard entries. */
data class ClientTeam(
    val name: String,
    val displayName: Component,
    val prefix: Component,
    val suffix: Component,
    val color: NamedTextColor?,
    val entries: Set<String>,
)

/**
 * One sidebar line: the [text] on the left and the [score] on the right. [scoreText] is the score
 * as drawn after number formats: empty for `NumberFormat.blank()`, the fixed text for `fixed(...)`.
 */
data class SidebarLine(val text: Component, val score: Int, val scoreText: Component)

/** The sidebar as the client draws it: title, then up to 15 lines, highest score first. */
data class ClientSidebar(val title: Component, val lines: List<SidebarLine>)

/** The scoreboard state of one client: objectives, which slot shows which, and teams. */
data class ClientScoreboard(
    val objectives: Map<String, ClientObjective>,
    val displaySlots: Map<DisplaySlot, String>,
    val teams: Map<String, ClientTeam>,
    /** The sidebar this player sees, or null if none is shown. */
    val sidebar: ClientSidebar?,
) {
    /** The objective shown in [slot], or null. */
    fun objectiveIn(slot: DisplaySlot): ClientObjective? = displaySlots[slot]?.let(objectives::get)

    /** The team [entry] belongs to, or null. */
    fun teamOf(entry: String): ClientTeam? = teams.values.firstOrNull { entry in it.entries }
}

/**
 * The scoreboard this client currently knows, built from the objective, score and team packets
 * it received. Covers Bukkit scoreboards and libraries that send scoreboard packets directly.
 */
suspend fun Player.clientScoreboard(): ClientScoreboard {
    val objectives = LinkedHashMap<String, ClientObjective>()
    val slots = LinkedHashMap<NmsDisplaySlot, String>()
    val teams = LinkedHashMap<String, ClientTeam>()
    // Number formats stay internal: objective -> format, objective -> owner -> override.
    val objectiveFormats = HashMap<String, NumberFormat?>()
    val scoreFormats = HashMap<String, MutableMap<String, NumberFormat?>>()
    for (packet in shownStatePackets()) {
        when (packet) {
            is ClientboundSetObjectivePacket -> when (packet.method) {
                ClientboundSetObjectivePacket.METHOD_REMOVE -> {
                    objectives.remove(packet.objectiveName)
                    objectiveFormats.remove(packet.objectiveName)
                    scoreFormats.remove(packet.objectiveName)
                    slots.values.removeIf { it == packet.objectiveName }
                }
                else -> {
                    val old = objectives[packet.objectiveName]
                    objectives[packet.objectiveName] = ClientObjective(
                        packet.objectiveName, PaperAdventure.asAdventure(packet.displayName), old?.scores.orEmpty(),
                    )
                    objectiveFormats[packet.objectiveName] = packet.numberFormat.orElse(null)
                }
            }
            is ClientboundSetDisplayObjectivePacket -> {
                val objective = packet.objectiveName
                // The client clears the slot when it doesn't know the objective.
                if (objective.isNullOrEmpty() || objective !in objectives) slots.remove(packet.slot) else slots[packet.slot] = objective
            }
            is ClientboundSetScorePacket -> objectives.computeIfPresent(packet.objectiveName()) { _, objective ->
                val score = ClientScore(packet.score(), packet.display().orElse(null)?.let(PaperAdventure::asAdventure))
                scoreFormats.getOrPut(objective.name) { HashMap() }[packet.owner()] = packet.numberFormat().orElse(null)
                objective.copy(scores = objective.scores + (packet.owner() to score))
            }
            is ClientboundResetScorePacket -> {
                val target = packet.objectiveName()
                objectives.replaceAll { name, objective ->
                    if (target.isNullOrEmpty() || target == name) {
                        scoreFormats[name]?.remove(packet.owner())
                        objective.copy(scores = objective.scores - packet.owner())
                    } else {
                        objective
                    }
                }
            }
            is ClientboundSetPlayerTeamPacket -> applyTeamPacket(teams, packet)
        }
    }
    val bukkitSlots = slots.entries.associate { (slot, name) -> CraftScoreboardTranslations.toBukkitSlot(slot) to name }
    // Like the vanilla client: a sidebar for the viewer's team colour takes precedence.
    val ownTeamColor = teams.values.firstOrNull { name in it.entries }?.color
    val sidebarName = ownTeamColor?.let { color -> PaperAdventure.asVanilla(color)?.let { slots[it.displaySlot()] } }
        ?: slots[NmsDisplaySlot.SIDEBAR]
    val sidebar = sidebarName?.let(objectives::get)?.let { objective ->
        sidebarOf(objective, teams.values) { owner, value ->
            val format = scoreFormats[objective.name]?.get(owner) ?: objectiveFormats[objective.name] ?: StyledFormat.SIDEBAR_DEFAULT
            PaperAdventure.asAdventure(format.format(value))
        }
    }
    return ClientScoreboard(objectives, bukkitSlots, teams, sidebar)
}

/** The sidebar this player sees, or null. Shorthand for `clientScoreboard().sidebar`. */
suspend fun Player.sidebar(): ClientSidebar? = clientScoreboard().sidebar

private fun applyTeamPacket(teams: MutableMap<String, ClientTeam>, packet: ClientboundSetPlayerTeamPacket) {
    val name = packet.name
    if (packet.teamAction == ClientboundSetPlayerTeamPacket.Action.REMOVE) {
        teams.remove(name)
        return
    }
    var team = teams[name] ?: ClientTeam(name, Component.text(name), Component.empty(), Component.empty(), null, emptySet())
    packet.parameters.ifPresent { p ->
        team = team.copy(
            displayName = PaperAdventure.asAdventure(p.displayName()),
            prefix = PaperAdventure.asAdventure(p.playerPrefix()),
            suffix = PaperAdventure.asAdventure(p.playerSuffix()),
            color = p.color().orElse(null)?.let(PaperAdventure::asAdventure),
        )
    }
    when (packet.playerAction) {
        ClientboundSetPlayerTeamPacket.Action.ADD -> {
            // An entry belongs to at most one team; joining one leaves the previous.
            teams.replaceAll { _, other -> other.copy(entries = other.entries - packet.players) }
            team = team.copy(entries = team.entries + packet.players)
        }
        ClientboundSetPlayerTeamPacket.Action.REMOVE -> team = team.copy(entries = team.entries - packet.players.toSet())
        null -> {}
    }
    teams[name] = team
}

private fun sidebarOf(
    objective: ClientObjective,
    teams: Collection<ClientTeam>,
    scoreText: (owner: String, value: Int) -> Component,
): ClientSidebar {
    val lines = objective.scores.entries
        .filterNot { it.key.startsWith("#") }
        .sortedWith(compareByDescending<Map.Entry<String, ClientScore>> { it.value.value }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.key })
        .take(15)
        .map { (owner, score) ->
            val name = score.display ?: Component.text(owner)
            val team = teams.firstOrNull { owner in it.entries }
            val text = if (team == null) name else Component.textOfChildren(team.prefix, name, team.suffix).color(team.color)
            SidebarLine(text, score.value, scoreText(owner, score.value))
        }
    return ClientSidebar(objective.displayName, lines)
}

// ---- tab list ----

/** The tab list header the client currently shows (empty if none was sent). */
suspend fun Player.tabListHeader(): Component = lastTabList()?.header()?.let(PaperAdventure::asAdventure) ?: Component.empty()

/** The tab list footer the client currently shows (empty if none was sent). */
suspend fun Player.tabListFooter(): Component = lastTabList()?.footer()?.let(PaperAdventure::asAdventure) ?: Component.empty()

private suspend fun Player.lastTabList(): ClientboundTabListPacket? =
    shownStatePackets().lastOrNull { it is ClientboundTabListPacket } as ClientboundTabListPacket?

// ---- particles ----

/**
 * A particle packet the client received. [type] is the particle's key, e.g. `minecraft:flame`
 * (compare with `Particle.FLAME.key()`). [offset] is the spread, [speed] the extra/speed value
 * (the x axis, for the rare packets with a different speed per axis).
 */
data class ReceivedParticle(
    val type: Key,
    val position: Vector,
    val offset: Vector,
    val speed: Float,
    val count: Int,
    val force: Boolean,
)

/** Particle packets received, oldest first. One packet may stand for many particles ([ReceivedParticle.count]). */
suspend fun Player.particles(): List<ReceivedParticle> = receivedPackets().mapNotNull { packet ->
    if (packet !is ClientboundLevelParticlesPacket) return@mapNotNull null
    val key = BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle().type) ?: return@mapNotNull null
    ReceivedParticle(
        PaperAdventure.asAdventure(key),
        Vector(packet.x(), packet.y(), packet.z()),
        Vector(packet.xDist().toDouble(), packet.yDist().toDouble(), packet.zDist().toDouble()),
        packet.xMaxSpeed(),
        packet.count(),
        packet.overrideLimiter(),
    )
}

// ---- resource packs ----

/** A resource pack the server asked the client to load. */
data class ReceivedResourcePack(
    val id: UUID,
    val url: String,
    val hash: String,
    val required: Boolean,
    val prompt: Component?,
)

/** Resource pack requests received during play, oldest first. */
suspend fun Player.resourcePacks(): List<ReceivedResourcePack> = receivedPackets().mapNotNull {
    if (it !is ClientboundResourcePackPushPacket) return@mapNotNull null
    ReceivedResourcePack(it.id(), it.url(), it.hash(), it.required(), it.prompt().orElse(null)?.let(PaperAdventure::asAdventure))
}
