package de.chaoscaot.demo

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack

/** A 9-slot GUI. Slot 4 holds a diamond that is given to the player when clicked. */
object ServerMenu {
    const val REWARD_SLOT = 4
    val TITLE: Component = Component.text("Server Menu")

    private class Holder : InventoryHolder {
        lateinit var inv: Inventory
        override fun getInventory() = inv
    }

    fun menuItem(): ItemStack = ItemStack(Material.COMPASS).apply { editMeta { it.displayName(TITLE) } }

    fun isMenuItem(item: ItemStack?) = item?.type == Material.COMPASS && item.itemMeta?.displayName() == TITLE

    fun open(player: Player) {
        val holder = Holder()
        holder.inv = Bukkit.createInventory(holder, 9, TITLE).apply { setItem(REWARD_SLOT, ItemStack(Material.DIAMOND)) }
        player.openInventory(holder.inv)
    }

    fun handleClick(event: InventoryClickEvent) {
        if (event.view.topInventory.holder !is Holder) return
        event.isCancelled = true
        if (event.rawSlot != REWARD_SLOT) return
        val player = event.whoClicked as Player
        player.inventory.addItem(ItemStack(Material.DIAMOND))
        player.sendMessage(Component.text("You claimed your daily diamond"))
        player.closeInventory()
    }
}
