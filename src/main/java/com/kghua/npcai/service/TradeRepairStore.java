package com.kghua.npcai.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.kghua.npcai.NpcAiMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.reflect.Type;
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
 * <p>只在 trade.repair 成功应用后写入；写盘失败仅记日志（幂等保护退化，但绝不影响修复本身）。
 */
public final class TradeRepairStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("trade_repair.json");

    private static final Map<String, Integer> APPLIED = new HashMap<>();
    private static boolean loaded = false;
    private static boolean loadFailed = false;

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

    /** 记录「该键已修复到 sold」并立即落盘 */
    public static synchronized void record(String key, int sold) {
        loadIfNeeded();
        APPLIED.put(key, sold);
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(APPLIED), StandardCharsets.UTF_8);
        } catch (IOException e) {
            NpcAiMod.LOGGER.error("[交易] 修复幂等键写盘失败（幂等保护退化，请勿重复执行修复）", e);
        }
    }

    private static void loadIfNeeded() {
        if (loaded) return;
        loaded = true;
        try {
            if (!Files.exists(FILE)) return;
            String json = Files.readString(FILE, StandardCharsets.UTF_8);
            Type type = new TypeToken<Map<String, Integer>>() {}.getType();
            Map<String, Integer> m = GSON.fromJson(json, type);
            APPLIED.clear();
            if (m != null) APPLIED.putAll(m);
        } catch (IOException | RuntimeException e) {
            // 文件在但读不出来（损坏/半写）：置 loadFailed，repair 将拒绝执行（见 ready()）
            loadFailed = true;
            NpcAiMod.LOGGER.error("[交易] 修复幂等键读取失败，为避免重复扣减已禁用本次修复", e);
        }
    }
}
