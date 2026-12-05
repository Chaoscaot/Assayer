package de.maxsp.shop

import de.maxsp.shared.SharedLib
import de.maxsp.shared.Wallets
import org.bukkit.plugin.java.JavaPlugin

class ShopPlugin : JavaPlugin() {
    val wallets: Wallets get() = getPlugin(SharedLib::class.java).wallets()
}
