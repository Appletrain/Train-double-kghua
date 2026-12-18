package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import net.minecraft.server.level.ServerPlayer;

/** 日切、上限、写入与失败回滚都由 Lottery 处理。 */
public final class FactionCardQuotaService {
    private FactionCardQuotaService() {}

    public static int remaining(ServerPlayer player) {
        if (player == null) return 0;
        try {
            return LotteryOperations.current().remainingUses(player);
        } catch (RuntimeException | LinkageError unavailable) {
            return 0;
        }
    }

    public static int deduct(ServerPlayer player, int amount) {
        if (player == null || amount <= 0) return 0;
        return LotteryOperations.current().deductUses(player, amount);
    }
}
