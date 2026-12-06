package de.chaoscaot.demo

import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.actionBars
import de.chaoscaot.assayer.command
import de.chaoscaot.assayer.interact
import de.chaoscaot.assayer.lastMessage
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.leftClick
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldBeLessThan
import de.chaoscaot.assayer.shouldBeType
import de.chaoscaot.assayer.shouldContainItem
import de.chaoscaot.assayer.shouldContainMessage
import de.chaoscaot.assayer.shouldHaveText
import de.chaoscaot.assayer.titles
import de.chaoscaot.assayer.plainText
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Villager
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.block.BlockBreakEvent

/** End-to-end: blocks, entities and scheduled tasks. */
class WorldSpec : PaperSpec({
    tags(Tags.E2E)

    test("mining diamond ore in survival is rewarded") {
        val player = player { gameMode = GameMode.SURVIVAL; location = origin }
        val ore = setBlock(origin.clone().add(1.0, 0.0, 0.0), Material.DIAMOND_ORE)
        // Paper API: break as this player (fires BlockBreakEvent with the player's tool).
        player.breakBlock(ore)
        ore shouldBeType Material.AIR
        player.inventory.shouldContainItem(Material.EMERALD)
        player.actionBars().last().plainText() shouldBe "Diamonds mined: 1"
    }

    test("creative players break blocks instantly but earn nothing") {
        val player = player { gameMode = GameMode.CREATIVE; location = origin }
        val ore = setBlock(origin.clone().add(1.0, 0.0, 0.0), Material.DIAMOND_ORE)
        val event = expectEvent<BlockBreakEvent> { player.leftClick(ore) }
        event.block.location shouldBe ore.location
        ore shouldBeType Material.AIR
        plugin<DemoPlugin>().stats.diamonds(player) shouldBe 0
    }

    test("the shopkeeper villager is closed") {
        val player = player { location = origin }
        val villager = spawn<Villager>(origin.clone().add(1.0, 0.0, 0.0)) { it.customName(Component.text("Shopkeeper")) }
        player.interact(villager)
        player.lastMessage() shouldHaveText "The shop is closed"
    }

    test("right-clicking an armor stand fires the event with the clicked position") {
        val player = player { location = origin }
        val stand = spawn<ArmorStand>(origin.clone().add(1.0, 0.0, 0.0))
        val clickedAt = recordEvents<PlayerInteractAtEntityEvent>()
        val clicked = recordEvents<PlayerInteractEntityEvent>()
        player.interact(stand)
        eventually { clickedAt.shouldHaveFired(1) }
        // Before 26.1 the client sends a second packet only if the first did nothing, and for a
        // plain armor stand clicked with an empty hand it does something. From 26.1 on the server
        // fires both events itself.
        if (Bukkit.getMinecraftVersion().startsWith("1.")) {
            awaitTicks(2)
            clicked.shouldNotHaveFired()
        }
    }

    test("countdown shows titles over three seconds", timeout = kotlin.time.Duration.parse("10s")) {
        val player = player()
        player.command("countdown")
        awaitTicks(70)
        player.titles().map { it.plainText() } shouldBe listOf("3", "2", "1")
        player.actionBars().last().plainText() shouldBe "Go!"
    }

    test("awaited ticks are fast-forwarded") {
        // The demo sets fastForwardTicks; 100 ticks take 5 s at normal speed.
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        awaitTicks(100)
        start.elapsedNow() shouldBeLessThan kotlin.time.Duration.parse("2s")
    }

    test("eventually waits for asynchronous effects") {
        val player = player()
        player.command("countdown")
        eventually { player.actionBars().map { it.plainText() }.contains("Go!") shouldBe true }
    }

    test("menu command needs a player executor") {
        console("menu").success shouldBe true
        player().also { it.command("menu") }.openInventory.title() shouldBe ServerMenu.TITLE
    }

    test("a broadcast reaches everyone") {
        val a = player()
        val b = player()
        server.broadcast(Component.text("Server restarting"))
        listOf(a, b).forEach { it.lastMessage() shouldHaveText "Server restarting" }
        a.messages() shouldContainMessage "restarting"
    }
})
