package de.chaoscaot.demo

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import org.bukkit.plugin.java.JavaPlugin

class DemoPlugin : JavaPlugin() {
    lateinit var stats: StatsService
        private set

    /** The message of the day. It is saved to `motd.txt` on disable and loaded on enable. */
    var motd: String? = null

    private val motdFile get() = dataFolder.resolve("motd.txt")

    override fun onEnable() {
        saveDefaultConfig()
        motd = motdFile.takeIf { it.isFile }?.readText()
        stats = StatsService(this)
        server.pluginManager.registerEvents(JoinListener(this), this)
        server.pluginManager.registerEvents(MenuListener(), this)
        server.pluginManager.registerEvents(MiningListener(this), this)
        server.pluginManager.registerEvents(ShopkeeperListener(), this)
        server.commandMap.register("demo", WarpCommand())

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            val commands = event.registrar()
            commands.register("greet", "Greets you or another player", GreetCommand())
            commands.register("heal", "Heals you", HealCommand())
            commands.register("countdown", "Shows a 3-2-1 countdown", CountdownCommand(this))
            commands.register("menu", "Opens the server menu", BasicCommand { source, _ ->
                (source.executor as? org.bukkit.entity.Player)?.let { ServerMenu.open(it) }
            })
        }
    }

    override fun onDisable() {
        motd?.let { motdFile.writeText(it) } ?: motdFile.delete()
    }
}
