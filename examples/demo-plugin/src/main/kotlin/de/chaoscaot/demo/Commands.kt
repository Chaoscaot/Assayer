package de.chaoscaot.demo

import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.command.ConsoleCommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.time.Duration

class GreetCommand : BasicCommand {
    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val target = args.firstOrNull()?.let { Bukkit.getPlayerExact(it) }
        if (args.isNotEmpty() && target == null) {
            source.sender.sendMessage(Component.text("Player ${args[0]} is not online", NamedTextColor.RED))
            return
        }
        if (target == null && source.sender is ConsoleCommandSender) {
            source.sender.sendMessage(Component.text("Hello, console!", NamedTextColor.GOLD))
            return
        }
        val name = target?.name ?: source.sender.name
        (target ?: source.sender).sendMessage(Component.text("Hello, $name!", NamedTextColor.GOLD))
    }
}

class HealCommand : BasicCommand {
    override fun permission() = "demo.heal"

    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val player = source.executor as? Player ?: run {
            source.sender.sendMessage("Only players can be healed")
            return
        }
        // Not the max-health attribute: its constant was renamed in 1.21.3, and the demo runs on 1.21 too.
        @Suppress("DEPRECATION")
        player.health = player.maxHealth
        player.foodLevel = 20
        player.sendMessage(Component.text("You have been healed", NamedTextColor.GREEN))
    }
}

class CountdownCommand(private val plugin: Plugin) : BasicCommand {
    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val player = source.executor as? Player ?: return
        for (i in 3 downTo 1) {
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                player.showTitle(Title.title(Component.text("$i"), Component.empty(), Title.Times.times(Duration.ZERO, Duration.ofSeconds(1), Duration.ZERO)))
            }, (3 - i) * 20L)
        }
        Bukkit.getScheduler().runTaskLater(plugin, Runnable { player.sendActionBar(Component.text("Go!")) }, 60L)
    }
}
