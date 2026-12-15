package com.cowboymod.duel;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 决斗中的「全员做题」暂停状态。
 *
 * <p>小镇做题家的强制试题由 SRE 的 {@code ServerPacketPreconditions.issueForcedProblemSet}
 * 下发、{@code consumeForcedProblemSet} 收卷；本类只镜像这两个时点，供决斗 tick 判断
 * 双方是否仍在做题（不修改 SRE 源码）。TTL 到期也会自动视为结束，防止异常客户端不回包。</p>
 */
public final class DuelExamTracker {
    private DuelExamTracker() {}

    private static final Map<UUID, Long> ACTIVE_UNTIL = new ConcurrentHashMap<>();

    public static void issued(UUID player, long currentGameTime, long ttlTicks) {
        if (player == null) return;
        ACTIVE_UNTIL.put(player, currentGameTime + Math.max(200L, ttlTicks));
    }

    public static void consumed(UUID player) {
        if (player != null) ACTIVE_UNTIL.remove(player);
    }

    public static boolean isActive(UUID player, long currentGameTime) {
        if (player == null) return false;
        Long until = ACTIVE_UNTIL.get(player);
        if (until == null) return false;
        if (currentGameTime > until) {
            ACTIVE_UNTIL.remove(player, until);
            return false;
        }
        return true;
    }

    public static void clear() {
        ACTIVE_UNTIL.clear();
    }
}
