package de.chaoscaot.greeter;

import org.apache.commons.collections4.Bag;
import org.apache.commons.collections4.bag.HashBag;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class GreeterPlugin extends JavaPlugin {
    /** How often each name was greeted, from a library the server loads for this plugin (`libraries:` in plugin.yml). */
    private final Bag<String> greeted = new HashBag<>();

    public Bag<String> greeted() {
        return greeted;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        greeted.add(args[0]);
        sender.sendMessage("Hello, " + args[0] + "! (greeting #" + greeted.getCount(args[0]) + ")");
        return true;
    }
}
