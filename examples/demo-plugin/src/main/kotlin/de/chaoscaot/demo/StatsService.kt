package de.chaoscaot.demo

import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin

/** Per-player statistics stored in the player's persistent data container. */
class StatsService(plugin: Plugin) {
    private val diamondsKey = NamespacedKey(plugin, "diamonds")

    fun diamonds(player: Player): Int = player.persistentDataContainer.getOrDefault(diamondsKey, PersistentDataType.INTEGER, 0)

    fun addDiamonds(player: Player, amount: Int): Int {
        require(amount > 0) { "amount must be positive" }
        val total = diamonds(player) + amount
        player.persistentDataContainer.set(diamondsKey, PersistentDataType.INTEGER, total)
        return total
    }
}
