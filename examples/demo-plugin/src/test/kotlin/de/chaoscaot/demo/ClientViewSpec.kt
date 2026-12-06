package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.bossBars
import de.chaoscaot.assayer.clearReceived
import de.chaoscaot.assayer.particles
import de.chaoscaot.assayer.plainText
import de.chaoscaot.assayer.resourcePacks
import de.chaoscaot.assayer.clientScoreboard
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeEmpty
import de.chaoscaot.assayer.shouldHaveSize
import de.chaoscaot.assayer.shouldHaveText
import de.chaoscaot.assayer.shouldNotBeNull
import de.chaoscaot.assayer.sidebar
import de.chaoscaot.assayer.tabListFooter
import de.chaoscaot.assayer.tabListHeader
import io.papermc.paper.scoreboard.numbers.NumberFormat
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Particle
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.util.Vector
import java.net.URI
import java.util.UUID

/** What a client shows, read through the typed accessors instead of raw packets. */
class ClientViewSpec : PaperSpec({
    tags(Tags.E2E)

    test("boss bars follow updates and removal") {
        val player = player()
        val bar = BossBar.bossBar(Component.text("Wave 1"), 0.5f, BossBar.Color.RED, BossBar.Overlay.PROGRESS)
        player.showBossBar(bar)
        bar.progress(0.25f)
        bar.addFlag(BossBar.Flag.DARKEN_SCREEN)

        val shown = player.bossBars().single()
        shown.name shouldHaveText "Wave 1"
        shown.progress shouldBe 0.25f
        shown.color shouldBe BossBar.Color.RED
        shown.flags shouldBe setOf(BossBar.Flag.DARKEN_SCREEN)

        player.clearReceived() // only clears the history, the bar stays on screen
        player.bossBars() shouldHaveSize 1
        player.hideBossBar(bar)
        player.bossBars().shouldBeEmpty()
    }

    test("sidebar lines render like the client, team prefixes included") {
        val player = player()
        val board = Bukkit.getScoreboardManager().newScoreboard
        val objective = board.registerNewObjective("stats", Criteria.DUMMY, Component.text("Stats"))
        objective.displaySlot = DisplaySlot.SIDEBAR
        objective.numberFormat(NumberFormat.blank())
        board.registerNewTeam("kills").apply {
            prefix(Component.text("» "))
            suffix(Component.text(": 3"))
            color(NamedTextColor.RED)
            addEntry("Kills")
        }
        board.registerNewTeam("plain").addEntry("Plain")
        objective.getScore("Kills").score = 3
        objective.getScore("Plain").apply {
            score = 1
            numberFormat(NumberFormat.fixed(Component.text("one")))
        }
        objective.getScore("online").apply {
            score = 0
            customName(Component.text("Online: 1"))
        }
        player.scoreboard = board

        val sidebar = player.sidebar().shouldNotBeNull()
        sidebar.title shouldHaveText "Stats"
        sidebar.lines.map { it.text.plainText() } shouldBe listOf("» Kills: 3", "Plain", "Online: 1")
        sidebar.lines.map { it.score } shouldBe listOf(3, 1, 0)
        sidebar.lines.map { it.scoreText.plainText() } shouldBe listOf("", "one", "")

        val scoreboard = player.clientScoreboard()
        scoreboard.objectiveIn(DisplaySlot.SIDEBAR)?.name shouldBe "stats"
        scoreboard.teamOf("Kills")?.color shouldBe NamedTextColor.RED
        scoreboard.teamOf("Plain").shouldNotBeNull().color shouldBe null
    }

    test("tab list header and footer") {
        val player = player()
        player.sendPlayerListHeaderAndFooter(Component.text("Welcome"), Component.text("play.example.net"))
        player.tabListHeader() shouldHaveText "Welcome"
        player.tabListFooter() shouldHaveText "play.example.net"
    }

    test("particles sent to the player") {
        val player = player { location = origin }
        player.spawnParticle(Particle.FLAME, origin, 1)
        player.clearReceived() // hides the particle above
        player.spawnParticle(Particle.FLAME, origin, 5, 0.5, 1.0, 0.5, 0.01)

        val particle = player.particles().single { it.type == Particle.FLAME.key() }
        particle.count shouldBe 5
        particle.position shouldBe Vector(origin.x, origin.y, origin.z)
        particle.offset shouldBe Vector(0.5, 1.0, 0.5)
    }

    test("resource pack requests") {
        val player = player()
        val id = UUID.randomUUID()
        player.sendResourcePacks(
            ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(id, URI("https://example.net/pack.zip"), "0123456789abcdef0123456789abcdef01234567"))
                .required(true)
                .prompt(Component.text("Please accept")),
        )

        val pack = player.resourcePacks().single()
        pack.id shouldBe id
        pack.url shouldBe "https://example.net/pack.zip"
        pack.required shouldBe true
        pack.prompt shouldHaveText "Please accept"
    }
})
