package de.chaoscaot.shared;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class Wallets {
    private final Map<UUID, Long> balances = new HashMap<>();

    public long balance(UUID player) {
        return balances.getOrDefault(player, 0L);
    }

    public void deposit(UUID player, long amount) {
        balances.merge(player, amount, Long::sum);
    }
}
