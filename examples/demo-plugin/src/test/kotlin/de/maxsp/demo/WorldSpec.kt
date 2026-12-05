package de.maxsp.demo

import de.maxsp.mctest.PaperSpec
import de.maxsp.mctest.Tags
import de.maxsp.mctest.actionBars
import de.maxsp.mctest.command
import de.maxsp.mctest.interact
import de.maxsp.mctest.lastMessage
import de.maxsp.mctest.messages
import de.maxsp.mctest.leftClick
import de.maxsp.mctest.shouldBe
import de.maxsp.mctest.shouldBeType
import de.maxsp.mctest.shouldContainItem
import de.maxsp.mctest.shouldContainMessage
import de.maxsp.mctest.shouldHaveText
import de.maxsp.mctest.titles
import de.maxsp.mctest.plainText
import net.kyori.adventure.text.Component
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.entity.Villager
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

    test("countdown shows titles over three seconds", timeout = kotlin.time.Duration.parse("10s")) {
        val player = player()
        player.command("countdown")
        awaitTicks(70)
        player.titles().map { it.plainText() } shouldBe listOf("3", "2", "1")
        player.actionBars().last().plainText() shouldBe "Go!"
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
