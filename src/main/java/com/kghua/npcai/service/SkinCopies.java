package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.kghua.npcai.NpcAiLog;
import java.util.UUID;

/** 份数由 Lottery 统一读写。无法读取时保留整行锁定的回退语义。 */
public final class SkinCopies {
    private static long lastOpWarnAt;
    private SkinCopies() {}

    public static boolean available() {
        try {
            return LotteryOperations.available();
        } catch (LinkageError unavailable) {
            opWarn("接入", unavailable);
            return false;
        }
    }

    /** 未知返回 -1，不能将加载失败视为零份。 */
    public static int count(UUID uuid, String type, String skin) {
        if (!available()) return -1;
        try {
            return LotteryOperations.inventory().skinCopies(uuid, type, skin);
        } catch (RuntimeException | LinkageError failure) {
            opWarn("读取", failure);
            return -1;
        }
    }

    public static boolean add(UUID uuid, String type, String skin, int delta) {
        if (!available() || delta == 0) return false;
        try {
            return LotteryOperations.current().adjustCopies(uuid, type, skin, delta);
        } catch (RuntimeException | LinkageError failure) {
            opWarn("增加", failure);
            return false;
        }
    }

    public static boolean set(UUID uuid, String type, String skin, int value) {
        if (!available() || value < 0) return false;
        try {
            return LotteryOperations.current().setCopies(uuid, type, skin, value);
        } catch (RuntimeException | LinkageError failure) {
            opWarn("设置", failure);
            return false;
        }
    }

    private static synchronized void opWarn(String what, Throwable failure) {
        long now = System.currentTimeMillis();
        if (now - lastOpWarnAt < 60_000) return;
        lastOpWarnAt = now;
        NpcAiLog.LOGGER.warn("[交易] 皮肤份数{}失败（本次按旧语义/失败处理）", what, failure);
    }
}
