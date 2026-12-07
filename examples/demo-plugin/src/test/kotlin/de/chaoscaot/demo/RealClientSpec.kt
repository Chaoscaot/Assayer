package de.chaoscaot.demo

import de.chaoscaot.assayer.*
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.event.inventory.InventoryType
import kotlin.time.Duration.Companion.minutes

/**
 * The same flows driven by a real, unmodified Minecraft client: it decodes what the server sends
 * and acts through its own code. Only on the Paper version the harness was built for (26.3), so
 * build.gradle.kts leaves the `real-client` tag out on other versions.
 */
class RealClientSpec : PaperSpec({
    tags(Tags.E2E, "real-client")

    // The first test starts the client, a download included on a new machine; the others reuse it.
    test("the client claims the diamond with a click right after the menu opened", timeout = 3.minutes) {
        val player = player { realClient = true }
        ServerMenu.open(player)
        player.realClient.click(ServerMenu.REWARD_SLOT)
        player.inventory.shouldContainItem(Material.DIAMOND)
        player.openInventory.type shouldBe InventoryType.CRAFTING
        player.realClient.screen().shouldBeNull()
        player.realClient.chatLines() shouldContain "You claimed your daily diamond"
    }

    test("the client shows the menu's title and items", timeout = 3.minutes) {
        val player = player { realClient = true }
        ServerMenu.open(player)
        val menu = player.realClient.screen().shouldNotBeNull()
        menu.title shouldBe "Server Menu"
        menu.items[ServerMenu.REWARD_SLOT]?.type shouldBe Material.DIAMOND.key()
        player.realClient.screenshot("server-menu").isFile.shouldBeTrue("screenshot was not written")
    }

    test("a command typed in the client runs on the server", timeout = 3.minutes) {
        val player = player { realClient = true }
        player.realClient.command("greet")
        player.messages() shouldContainMessage "Hello, ${player.name}!"
        player.realClient.chatLines() shouldContain "Hello, ${player.name}!"
    }

    test("a command's effect is visible as soon as command() returns", timeout = 3.minutes) {
        val player = player {
            realClient = true
            permission("demo.heal")
        }
        player.health = 5.0
        player.realClient.command("heal")
        player.health shouldBe 20.0 // the default max health
    }

    test("a player who left rejoins with the same real client", timeout = 3.minutes) {
        val first = player("Returning") { realClient = true }
        val firstClient = first.realClient
        first.quit()
        val again = player("Returning") {
            realClient = true
            keepPlayerData = true
        }
        again.realClient.command("greet")
        again.messages() shouldContainMessage "Hello, Returning!"
        shouldThrow<IllegalStateException> { first.realClient }
        shouldThrow<IllegalStateException> { firstClient.view() }
    }

    test("clicking or closing without an open menu fails instead of using the inventory", timeout = 3.minutes) {
        val player = player { realClient = true }
        shouldThrow<IllegalStateException> { player.realClient.click(0) }
        shouldThrow<IllegalStateException> { player.realClient.closeContainer() }
    }

    test("a kicked player rejoins right away", timeout = 3.minutes) {
        player("Kicked") { realClient = true }.kick(Component.text("Bye"))
        val again = player("Kicked") { realClient = true }
        again.realClient.command("greet")
        again.messages() shouldContainMessage "Hello, Kicked!"
    }

    test("a kick reason reaches the client's disconnect screen", timeout = 3.minutes) {
        val player = player { realClient = true }
        player.kick(Component.text("Come back tomorrow"))
        eventually { player.realClient.view().disconnectReason shouldBe "Come back tomorrow" }
    }
})
