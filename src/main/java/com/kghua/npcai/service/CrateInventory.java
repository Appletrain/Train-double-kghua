package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

final class CrateInventory {
    private CrateInventory() {}

    static Optional<Map<String, Integer>> read(UUID player) {
        try {
            return LotteryOperations.inventory().readInventory(player);
        } catch (RuntimeException | LinkageError unavailable) {
            return Optional.empty();
        }
    }
}
