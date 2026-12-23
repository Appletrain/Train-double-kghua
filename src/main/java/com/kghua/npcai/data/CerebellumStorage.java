package com.kghua.npcai.data;

import com.google.gson.*;
import com.kghua.npcai.NpcAiLog;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 小脑设置与玩家计数存储（随世界存档隔离）。
 */
public class CerebellumStorage {
    private static CerebellumSettings settings = new CerebellumSettings();
    private static final Map<UUID, Integer> DEATH_COUNTS = new HashMap<>();
    private static final Map<UUID, Integer> PUNISHMENT_COUNTS = new HashMap<>();
    private static final Map<UUID, Integer> PENDING_PUNISHMENTS = new HashMap<>();
    private static final Map<UUID, Integer> BE_CEREBELLUMED_COUNTS = new HashMap<>();
    private static final Map<UUID, String> BE_CEREBELLUMED_NAMES = new HashMap<>();
    private static final Map<UUID, Integer> CURRENT_REQUIRED = new HashMap<>();
    private static final Map<UUID, Integer> CLEAN_ROUNDS = new HashMap<>();
    private static String lastBeResetDate = null;
    private static boolean loaded = false;

    static {
        NpcAiPaths.registerResetHook(CerebellumStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("cerebellum.json");
    }

    private static synchronized void resetCache() {
        settings = new CerebellumSettings();
        DEATH_COUNTS.clear();
        PUNISHMENT_COUNTS.clear();
        PENDING_PUNISHMENTS.clear();
        BE_CEREBELLUMED_COUNTS.clear();
        BE_CEREBELLUMED_NAMES.clear();
        CURRENT_REQUIRED.clear();
        CLEAN_ROUNDS.clear();
        lastBeResetDate = null;
        loaded = false;
    }

    public static CerebellumSettings getSettings() {
        ensureLoaded();
        return settings;
    }

    public static void setSettings(CerebellumSettings s) {
        ensureLoaded();
        settings = s;
        save();
    }

    public static int getDeathCount(UUID player) {
        ensureLoaded();
        return DEATH_COUNTS.getOrDefault(player, 0);
    }

    public static void incrementDeathCount(UUID player) {
        ensureLoaded();
        DEATH_COUNTS.put(player, getDeathCount(player) + 1);
        save();
    }

    public static int getPunishmentCount(UUID player) {
        ensureLoaded();
        return PUNISHMENT_COUNTS.getOrDefault(player, 0);
    }

    public static Map<UUID, Integer> getAllPunishmentCounts() {
        ensureLoaded();
        return new HashMap<>(PUNISHMENT_COUNTS);
    }

    public static Map<UUID, Integer> getAllCounts() {
        ensureLoaded();
        return new HashMap<>(DEATH_COUNTS);
    }

    /**
     * 游戏结束结算：扣小脑次数 required、累计惩罚次数 +1、待执行次数 +1。
     * 待执行惩罚不在下局立即执行，而是等玩家下次成为杀手阵营角色时消耗。
     */
    public static void settlePenalty(UUID player, int required) {
        ensureLoaded();
        int current = DEATH_COUNTS.getOrDefault(player, 0);
        DEATH_COUNTS.put(player, Math.max(0, current - required));
        PUNISHMENT_COUNTS.put(player, PUNISHMENT_COUNTS.getOrDefault(player, 0) + 1);
        PENDING_PUNISHMENTS.put(player, PENDING_PUNISHMENTS.getOrDefault(player, 0) + 1);
        save();
    }

    /** 待执行惩罚次数 */
    public static int getPendingCount(UUID player) {
        ensureLoaded();
        return PENDING_PUNISHMENTS.getOrDefault(player, 0);
    }

    /** 消耗一次待执行惩罚（归零时移除条目） */
    public static void consumePending(UUID player) {
        ensureLoaded();
        int c = PENDING_PUNISHMENTS.getOrDefault(player, 0);
        if (c > 1) {
            PENDING_PUNISHMENTS.put(player, c - 1);
        } else {
            PENDING_PUNISHMENTS.remove(player);
        }
        save();
    }

    public static Map<UUID, Integer> getAllPendingCounts() {
        ensureLoaded();
        return new HashMap<>(PENDING_PUNISHMENTS);
    }

    /** 被小脑次数 +1（记录名字用于离线显示） */
    public static void incrementBeCerebellumedCount(UUID victimUuid, String victimName) {
        if (victimUuid == null) return;
        ensureLoaded();
        BE_CEREBELLUMED_COUNTS.put(victimUuid, BE_CEREBELLUMED_COUNTS.getOrDefault(victimUuid, 0) + 1);
        if (victimName != null && !victimName.isEmpty()) {
            BE_CEREBELLUMED_NAMES.put(victimUuid, victimName);
        }
        save();
    }

    /** 被小脑次数（跨局累计） */
    public static int getBeCerebellumedCount(UUID victimUuid) {
        ensureLoaded();
        return victimUuid == null ? 0 : BE_CEREBELLUMED_COUNTS.getOrDefault(victimUuid, 0);
    }

    /** 被脑玩家最近一次显示名（无记录返回 null） */
    public static String getBeCerebellumedName(UUID victimUuid) {
        ensureLoaded();
        return victimUuid == null ? null : BE_CEREBELLUMED_NAMES.get(victimUuid);
    }

    /** 全部被小脑记录（UUID → 次数），供可怜之人方块排名 */
    public static Map<UUID, Integer> getAllBeCerebellumedCounts() {
        ensureLoaded();
        return new HashMap<>(BE_CEREBELLUMED_COUNTS);
    }

    /**
     * 被脑榜每日清空（09-01）：惰性检查，跨天（或首次加载）时清空被脑次数与名字。
     * 返回本次是否发生了重置，调用方（DeathEventHandler/NpcAiMod）在 true 时顺带清空被脑榜计分板。
     */
    public static boolean ensureBeDailyReset() {
        ensureLoaded();
        String today = LocalDate.now().toString();
        if (today.equals(lastBeResetDate)) return false;
        BE_CEREBELLUMED_COUNTS.clear();
        BE_CEREBELLUMED_NAMES.clear();
        lastBeResetDate = today;
        save();
        return true;
    }

    /** 递进模式：玩家当前所需小脑次数（缺省=设置最大值 requiredDeaths） */
    public static int getCurrentRequired(UUID player, int maxRequired) {
        ensureLoaded();
        int cur = CURRENT_REQUIRED.getOrDefault(player, 0);
        if (cur <= 0) return Math.max(1, maxRequired);
        return Math.min(Math.max(1, cur), Math.max(1, maxRequired));
    }

    /** 递进模式：受惩罚后阈值递减 1（最低 1），并清零连续干净回合 */
    public static void decreaseCurrentRequired(UUID player, int maxRequired) {
        ensureLoaded();
        int cur = getCurrentRequired(player, maxRequired);
        CURRENT_REQUIRED.put(player, Math.max(1, cur - 1));
        CLEAN_ROUNDS.remove(player);
        save();
    }

    /** 递进模式：一局未小脑 → 连续干净回合 +1；达到恢复回合数则阈值恢复上一级（上限=设置最大值）并清零 */
    public static void tickCleanRound(UUID player, int maxRequired, int recoveryRounds) {
        ensureLoaded();
        int clean = CLEAN_ROUNDS.getOrDefault(player, 0) + 1;
        if (clean >= Math.max(1, recoveryRounds)) {
            int cur = getCurrentRequired(player, maxRequired);
            CURRENT_REQUIRED.put(player, Math.min(Math.max(1, maxRequired), cur + 1));
            CLEAN_ROUNDS.remove(player);
        } else {
            CLEAN_ROUNDS.put(player, clean);
        }
        save();
    }

    /** 递进模式：清零连续干净回合（本局小脑过） */
    public static void resetCleanRounds(UUID player) {
        ensureLoaded();
        CLEAN_ROUNDS.remove(player);
        save();
    }

    public static synchronized void save() {
        AtomicFiles.writeStringAsync(file(), new GsonBuilder().setPrettyPrinting().create().toJson(snapshot()), "cerebellum");
    }

    static synchronized void syncPlayer(UUID id, JsonObject record) throws java.io.IOException {
        ensureLoaded();
        JsonObject root = snapshot();
        for (String name : NpcPlayerSync.Penalties.FIELDS) {
            JsonObject entries = root.getAsJsonObject(name);
            if (record.has(name)) entries.addProperty(id.toString(), record.get(name).getAsInt());
            else entries.remove(id.toString());
        }
        try {
            AtomicFiles.submitIo(() -> {
                try { AtomicFiles.writeString(file(), root.toString()); }
                catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }).join();
        } catch (java.util.concurrent.CompletionException e) { throw new java.io.IOException(e); }
        resetCache();
        ensureLoaded();
    }

    private static JsonObject snapshot() {
        JsonObject root = new JsonObject();
        root.add("settings", settings.toJson());
        JsonObject counts = new JsonObject();
        for (Map.Entry<UUID, Integer> e : DEATH_COUNTS.entrySet()) {
            counts.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("counts", counts);
        JsonObject punishmentCounts = new JsonObject();
        for (Map.Entry<UUID, Integer> e : PUNISHMENT_COUNTS.entrySet()) {
            punishmentCounts.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("punishmentCounts", punishmentCounts);
        JsonObject pendingPunishments = new JsonObject();
        for (Map.Entry<UUID, Integer> e : PENDING_PUNISHMENTS.entrySet()) {
            pendingPunishments.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("pendingPunishments", pendingPunishments);
        JsonObject beCerebellumedCounts = new JsonObject();
        for (Map.Entry<UUID, Integer> e : BE_CEREBELLUMED_COUNTS.entrySet()) {
            beCerebellumedCounts.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("beCerebellumedCounts", beCerebellumedCounts);
        JsonObject beCerebellumedNames = new JsonObject();
        for (Map.Entry<UUID, String> e : BE_CEREBELLUMED_NAMES.entrySet()) {
            beCerebellumedNames.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("beCerebellumedNames", beCerebellumedNames);
        JsonObject currentRequired = new JsonObject();
        for (Map.Entry<UUID, Integer> e : CURRENT_REQUIRED.entrySet()) {
            currentRequired.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("currentRequired", currentRequired);
        JsonObject cleanRounds = new JsonObject();
        for (Map.Entry<UUID, Integer> e : CLEAN_ROUNDS.entrySet()) {
            cleanRounds.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("cleanRounds", cleanRounds);
        root.addProperty("lastBeResetDate", lastBeResetDate);
        return root;
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        load();
        loaded = true;
    }

    private static void load() {
        try {
            Path f = file();
            if (Files.exists(f)) {
                String text = Files.readString(f);
                JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                if (root.has("settings")) {
                    settings = CerebellumSettings.fromJson(root.getAsJsonObject("settings"));
                }
                if (root.has("counts")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("counts").entrySet()) {
                        DEATH_COUNTS.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("punishmentCounts")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("punishmentCounts").entrySet()) {
                        PUNISHMENT_COUNTS.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("pendingPunishments")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("pendingPunishments").entrySet()) {
                        PENDING_PUNISHMENTS.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("beCerebellumedCounts")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("beCerebellumedCounts").entrySet()) {
                        BE_CEREBELLUMED_COUNTS.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("beCerebellumedNames")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("beCerebellumedNames").entrySet()) {
                        BE_CEREBELLUMED_NAMES.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
                    }
                }
                if (root.has("currentRequired")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("currentRequired").entrySet()) {
                        CURRENT_REQUIRED.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("cleanRounds")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("cleanRounds").entrySet()) {
                        CLEAN_ROUNDS.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                    }
                }
                if (root.has("lastBeResetDate") && !root.get("lastBeResetDate").isJsonNull()) {
                    lastBeResetDate = root.get("lastBeResetDate").getAsString();
                }
            }
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("Failed to load cerebellum settings", e);
        }
    }
}
