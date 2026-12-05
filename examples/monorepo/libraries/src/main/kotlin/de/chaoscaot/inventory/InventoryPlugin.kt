package de.chaoscaot.inventory

import org.apache.commons.collections4.Bag
import org.apache.commons.collections4.bag.HashBag
import org.bukkit.plugin.java.JavaPlugin

class InventoryPlugin : JavaPlugin() {
    /** Item counts, from a library the server loads for this plugin (`libraries:` in plugin.yml). */
    val stock: Bag<String> = HashBag()
}
