package de.chaoscaot.shop

import de.chaoscaot.shared.SharedLib
import de.chaoscaot.shared.Wallets
import org.bukkit.plugin.java.JavaPlugin

class ShopPlugin : JavaPlugin() {
    val wallets: Wallets get() = getPlugin(SharedLib::class.java).wallets()
}
