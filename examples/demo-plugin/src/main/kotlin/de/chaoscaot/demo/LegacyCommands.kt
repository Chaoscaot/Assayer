package de.chaoscaot.demo

import org.bukkit.Location
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/**
 * A pre-Brigadier command: a Bukkit [Command] registered straight on the CommandMap, the way
 * `plugin.yml` commands and older command frameworks work. Kept here to show that the harness
 * tests these exactly like Brigadier commands.
 */
class WarpCommand : Command("warp", "Teleports you to a warp", "/warp <spawn|arena>", listOf("wp")) {
    init {
        permission = "demo.warp"
    }

    override fun execute(sender: CommandSender, label: String, args: Array<String>): Boolean {
        if (!testPermission(sender)) return true
        val player = sender as? Player ?: run {
            sender.sendMessage("Only players can warp")
            return true
        }
        val name = args.firstOrNull()?.lowercase()
        val target = name?.let { warps(player)[it] }
        if (target == null) {
            sender.sendMessage("Usage: $usageMessage")
            return false
        }
        player.teleport(target)
        player.sendMessage("Warped to $name")
        return true
    }

    override fun tabComplete(sender: CommandSender, alias: String, args: Array<String>): List<String> =
        if (args.size == 1) WARPS.filter { it.startsWith(args[0].lowercase()) } else emptyList()

    private fun warps(player: Player): Map<String, Location> {
        val spawn = player.world.spawnLocation
        return mapOf("spawn" to spawn, "arena" to spawn.clone().add(10.0, 0.0, 0.0))
    }

    companion object {
        val WARPS = listOf("spawn", "arena")
    }
}
