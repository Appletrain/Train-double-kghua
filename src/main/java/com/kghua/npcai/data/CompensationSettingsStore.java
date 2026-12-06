package com.kghua.npcai.data;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 被小脑补偿设置存储（随世界存档隔离）。
 */
public class CompensationSettingsStore {
    private static CompensationSettings settings = new CompensationSettings();
    private static final List<CompensationPending> PENDING = new ArrayList<>();
    private static final Map<UUID, String> DELIVERED_DATES = new HashMap<>();
    private static boolean loaded = false;

    static {
        NpcAiPaths.registerResetHook(CompensationSettingsStore::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("compensation_settings.json");
    }

    private static synchronized void resetCache() {
        settings = new CompensationSettings();
        PENDING.clear();
        DELIVERED_DATES.clear();
        loaded = false;
    }

    public static CompensationSettings getSettings() {
        ensureLoaded();
        return settings;
    }

    public static void setSettings(CompensationSettings s) {
        ensureLoaded();
        settings = s;
        save();
    }

    public static List<CompensationPending> getPending() {
        ensureLoaded();
        return new ArrayList<>(PENDING);
    }

    public static void addPending(CompensationPending p) {
        ensureLoaded();
        PENDING.add(p);
        save();
    }

    public static void removePending(CompensationPending p) {
        ensureLoaded();
        PENDING.remove(p);
        save();
    }

    /** 今日是否已发过补偿（一天只触发一次） */
    public static boolean isDeliveredToday(UUID uuid) {
        ensureLoaded();
        if (uuid == null) return true;
        return LocalDate.now().toString().equals(DELIVERED_DATES.get(uuid));
    }

    /** 记录今日已发补偿 */
    public static void markDelivered(UUID uuid) {
        ensureLoaded();
        if (uuid == null) return;
        DELIVERED_DATES.put(uuid, LocalDate.now().toString());
        save();
    }

    private static void save() {
        JsonObject root = new JsonObject();
        root.add("settings", settings.toJson());
        JsonArray pending = new JsonArray();
        for (CompensationPending p : PENDING) {
            pending.add(p.toJson());
        }
        root.add("pending", pending);
        JsonObject delivered = new JsonObject();
        for (Map.Entry<UUID, String> e : DELIVERED_DATES.entrySet()) {
            delivered.addProperty(e.getKey().toString(), e.getValue());
        }
        root.add("deliveredDates", delivered);
        AtomicFiles.writeStringAsync(file(), new GsonBuilder().setPrettyPrinting().create().toJson(root), "compensation_settings");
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
                JsonObject root = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
                if (root.has("settings")) {
                    settings = CompensationSettings.fromJson(root.getAsJsonObject("settings"));
                }
                if (root.has("pending")) {
                    for (JsonElement e : root.getAsJsonArray("pending")) {
                        PENDING.add(CompensationPending.fromJson(e.getAsJsonObject()));
                    }
                }
                // 新格式：deliveredDates（uuid → 日期）；旧格式 deliveredMultiples（uuid → 倍数水位线）
                // 迁移为"今天已发"：被脑榜每日清空后旧倍数无意义，迁移成今日记录防重复发放
                if (root.has("deliveredDates")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("deliveredDates").entrySet()) {
                        try {
                            DELIVERED_DATES.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
                        } catch (IllegalArgumentException ignored) {
                            // 损坏的 uuid 键跳过
                        }
                    }
                } else if (root.has("deliveredMultiples")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("deliveredMultiples").entrySet()) {
                        try {
                            DELIVERED_DATES.put(UUID.fromString(e.getKey()), LocalDate.now().toString());
                        } catch (IllegalArgumentException ignored) {
                            // 损坏的 uuid 键跳过
                        }
                    }
                }
            }
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("Failed to load compensation settings", e);
        }
    }
}
