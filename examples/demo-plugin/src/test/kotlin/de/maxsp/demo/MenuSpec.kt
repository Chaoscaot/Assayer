package de.maxsp.demo

import de.maxsp.assayer.Click
import de.maxsp.assayer.PaperSpec
import de.maxsp.assayer.Tags
import de.maxsp.assayer.click
import de.maxsp.assayer.closeContainer
import de.maxsp.assayer.messages
import de.maxsp.assayer.shouldContainMessage
import de.maxsp.assayer.rightClickAir
import de.maxsp.assayer.shouldBe
import de.maxsp.assayer.shouldContainItem
import de.maxsp.assayer.shouldNotContainItem
import org.bukkit.Material
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryType

/** End-to-end GUI flow driven by client packets: right-click item, click slots, close. */
class MenuSpec : PaperSpec({
    tags(Tags.E2E)

    test("right-clicking the compass opens the menu") {
        val player = player()
        player.inventory.heldItemSlot = 0
        player.inventory.setItem(0, ServerMenu.menuItem())
        player.rightClickAir()
        player.openInventory.title() shouldBe ServerMenu.TITLE
    }

    context("with the menu open") {
        test("clicking the diamond claims it and closes the menu") {
            val player = player()
            ServerMenu.open(player)
            val click = expectEvent<InventoryClickEvent> { player.click(ServerMenu.REWARD_SLOT) }
            click.isCancelled shouldBe true
            player.inventory.shouldContainItem(Material.DIAMOND)
            // Not lastMessage(): vanilla also announces the "Diamonds!" advancement in chat.
            player.messages() shouldContainMessage "You claimed your daily diamond"
            player.openInventory.type shouldBe InventoryType.CRAFTING
        }

        test("items cannot be taken out with shift-click") {
            val player = player()
            ServerMenu.open(player)
            player.click(0, Click.SHIFT_LEFT)
            player.inventory.shouldNotContainItem(Material.DIAMOND)
            player.openInventory.title() shouldBe ServerMenu.TITLE
        }

        test("escape closes it with reason PLAYER") {
            val player = player()
            ServerMenu.open(player)
            val close = expectEvent<InventoryCloseEvent> { player.closeContainer() }
            close.reason shouldBe InventoryCloseEvent.Reason.PLAYER
        }
    }
})
