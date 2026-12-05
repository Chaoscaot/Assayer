package de.chaoscaot.shared;

import org.bukkit.plugin.java.JavaPlugin;

/** A library plugin other plugins on the server build on. */
public final class SharedLib extends JavaPlugin {
    private final Wallets wallets = new Wallets();

    public Wallets wallets() {
        return wallets;
    }
}
