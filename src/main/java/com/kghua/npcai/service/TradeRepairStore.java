package com.kghua.npcai.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * trade.repair 的幂等键文件（3.1.1）：npctalltome/trade_repair.json，
 * 键 {@code "<gameId>|<canonical>|<skin>"} → 已应用的 sold 值。
 *
 * <p>为什么必须有：修复公式是「份数 -=(sold - 已应用sold)」，第二次重跑若再减一遍会把
 * 正常玩家的份数越修越少（把「已卖出的那份」重复扣）。记录已应用值后：
 * 同键再来 sold ≤ 已应用 → 跳过；sold 变大（人工修正清单）→ 只补差额。
 *
 * <p>由 trade.repair 的持久结算阶段包围。候选先写盘后发布，失败关闭后续修复并保留原文件。
 */
public final class TradeRepairStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final Map<String, Integer> APPLIED = new HashMap<>();
    private static boolean loaded = false;
    private static boolean loadFailed = false;

    static {
        NpcAiPaths.registerResetHook(TradeRepairStore::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("trade_repair.json");
    }

    private static synchronized void resetCache() {
        APPLIED.clear();
        loaded = false;
        loadFailed = false;
    }

    private TradeRepairStore() {}

    /**
     * 幂等键文件是否可用（触发一次加载）。false = 文件存在但读不出来（损坏/半写）——
     * 此时修复必须拒绝执行：按「未修复」处理会把 sold 再扣一遍，越修越少。
     */
    public static synchronized boolean ready() {
        loadIfNeeded();
        return !loadFailed;
    }

    /** 该键已应用的 sold（0 = 从未修复过） */
    public static synchronized int appliedSold(String key) {
        loadIfNeeded();
        Integer v = APPLIED.get(key);
        return v == null ? 0 : v;
    }

    /** Legacy keys use display names, but casing/aliases must not reset an account's cumulative checkpoint. */
    public static synchronized int appliedSold(java.util.UUID player, String type, String skin) {
        loadIfNeeded();
        if (loadFailed) throw new IllegalStateException("Cumulative repair credentials unavailable");
        int sold = 0;
        String suffix = "|" + type + "|" + skin;
        for (var entry : APPLIED.entrySet()) {
            if (!entry.getKey().endsWith(suffix)) continue;
            String name = entry.getKey().substring(0, entry.getKey().length() - suffix.length());
            if (player.equals(com.kghua.npcai.webbridge.OfflineUuid.of(name))) sold = Math.max(sold, entry.getValue());
        }
        return sold;
    }

    /** 记录「该键已修复到 sold」并立即落盘 */
    public static synchronized boolean record(String key, int sold) {
        loadIfNeeded();
        if (loadFailed) return false;
        Map<String, Integer> candidate = new HashMap<>(APPLIED);
        candidate.put(key, sold);
        try {
            AtomicFiles.writeString(file(), GSON.toJson(candidate));
            APPLIED.clear();
            APPLIED.putAll(candidate);
            return true;
        } catch (IOException e) {
            loadFailed = true;
            NpcAiLog.LOGGER.error("[交易] 修复幂等键候选写盘失败，已停止后续修复", e);
            return false;
        }
    }

    private static void loadIfNeeded() {
        if (loaded) return;
        loaded = true;
        Path file = file();
        try {
            try {
                Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException absent) {
                return;
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            Map<String, Integer> m = new HashMap<>();
            for (var entry : object.entrySet()) {
                if (entry.getKey().isBlank() || !entry.getValue().isJsonPrimitive()
                        || !entry.getValue().getAsJsonPrimitive().isNumber()) {
                    throw new IllegalArgumentException("invalid cumulative repair credential");
                }
                int sold = entry.getValue().getAsBigDecimal().intValueExact();
                if (sold < 0) throw new IllegalArgumentException("negative cumulative repair credential");
                m.put(entry.getKey(), sold);
            }
            APPLIED.clear();
            APPLIED.putAll(m);
        } catch (IOException | RuntimeException e) {
            // 文件在但读不出来（损坏/半写）：置 loadFailed，repair 将拒绝执行（见 ready()）
            loadFailed = true;
            NpcAiLog.LOGGER.error("[交易] 修复幂等键读取失败，为避免重复扣减已禁用本次修复", e);
        }
    }
}
