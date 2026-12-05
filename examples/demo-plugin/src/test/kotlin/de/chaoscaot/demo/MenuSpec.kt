package de.chaoscaot.demo

import de.chaoscaot.assayer.Click
import de.chaoscaot.assayer.PaperSpec
import de.chaoscaot.assayer.Tags
import de.chaoscaot.assayer.click
import de.chaoscaot.assayer.closeContainer
import de.chaoscaot.assayer.messages
import de.chaoscaot.assayer.shouldContainMessage
import de.chaoscaot.assayer.rightClickAir
import de.chaoscaot.assayer.shouldBe
import de.chaoscaot.assayer.shouldContainItem
import de.chaoscaot.assayer.shouldNotContainItem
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
