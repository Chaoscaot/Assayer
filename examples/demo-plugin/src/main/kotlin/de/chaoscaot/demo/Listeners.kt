package de.chaoscaot.demo

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack

class JoinListener(private val plugin: DemoPlugin) : Listener {
    @EventHandler
    fun onPreLogin(event: AsyncPlayerPreLoginEvent) {
        if (event.name in plugin.config.getStringList("blocked-names")) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, Component.text("You are not welcome here"))
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        val template = plugin.config.getString("welcome-message", "Welcome!")!!
        player.sendMessage(MiniMessage.miniMessage().deserialize(template, Placeholder.unparsed("player", player.name)))
        if (!player.inventory.contains(Material.COMPASS)) player.inventory.addItem(ServerMenu.menuItem())
    }
}

class MenuListener : Listener {
    @EventHandler
    fun onInteract(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        if (!ServerMenu.isMenuItem(event.item)) return
        event.isCancelled = true
        ServerMenu.open(event.player)
    }

    @EventHandler
    fun onClick(event: org.bukkit.event.inventory.InventoryClickEvent) = ServerMenu.handleClick(event)
}

class MiningListener(private val plugin: DemoPlugin) : Listener {
    @EventHandler(ignoreCancelled = true)
    fun onBreak(event: BlockBreakEvent) {
        if (event.block.type != Material.DIAMOND_ORE || event.player.gameMode != GameMode.SURVIVAL) return
        val total = plugin.stats.addDiamonds(event.player, 1)
        event.player.sendActionBar(Component.text("Diamonds mined: $total"))
        event.player.inventory.addItem(ItemStack(Material.EMERALD, plugin.config.getInt("diamond-reward", 1)))
    }
}

class ShopkeeperListener : Listener {
    @EventHandler
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        val villager = event.rightClicked as? Villager ?: return
        if (villager.customName() != Component.text("Shopkeeper")) return
        event.isCancelled = true
        event.player.sendMessage(Component.text("The shop is closed"))
    }
}
