package com.kghua.npcai.data;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 被小脑补偿设置存储：补偿内容（四卡+抽奖+自动发放阈值）+ 离线待补发队列 + 已发倍数。
 * 文件：&lt;游戏目录&gt;/npctalltome/compensation_settings.json（"settings" + "pending" + "deliveredMultiples" 三节）。
 */
public class CompensationSettingsStore {
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("compensation_settings.json");
    private static CompensationSettings settings = new CompensationSettings();
    private static final List<CompensationPending> PENDING = new ArrayList<>();
    /** 已发补偿倍数水位线（uuid → 已发放的倍数）：计数不清零，达到阈值倍数时才发，发过不重复 */
    private static final Map<UUID, Integer> DELIVERED_MULTIPLES = new HashMap<>();
    private static boolean loaded = false;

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

    public static int getDeliveredMultiple(UUID uuid) {
        ensureLoaded();
        return DELIVERED_MULTIPLES.getOrDefault(uuid, 0);
    }

    public static void setDeliveredMultiple(UUID uuid, int multiple) {
        ensureLoaded();
        DELIVERED_MULTIPLES.put(uuid, multiple);
        save();
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            root.add("settings", settings.toJson());
            JsonArray pending = new JsonArray();
            for (CompensationPending p : PENDING) {
                pending.add(p.toJson());
            }
            root.add("pending", pending);
            JsonObject delivered = new JsonObject();
            for (Map.Entry<UUID, Integer> e : DELIVERED_MULTIPLES.entrySet()) {
                delivered.addProperty(e.getKey().toString(), e.getValue());
            }
            root.add("deliveredMultiples", delivered);
            Files.writeString(FILE, new GsonBuilder().setPrettyPrinting().create().toJson(root));
        } catch (IOException e) {
            NpcAiMod.LOGGER.error("Failed to save compensation settings", e);
        }
    }

    private static void ensureLoaded() {
        if (loaded) return;
        load();
        loaded = true;
    }

    private static void load() {
        try {
            if (Files.exists(FILE)) {
                JsonObject root = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
                if (root.has("settings")) {
                    settings = CompensationSettings.fromJson(root.getAsJsonObject("settings"));
                }
                if (root.has("pending")) {
                    for (JsonElement e : root.getAsJsonArray("pending")) {
                        PENDING.add(CompensationPending.fromJson(e.getAsJsonObject()));
                    }
                }
                if (root.has("deliveredMultiples")) {
                    for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("deliveredMultiples").entrySet()) {
                        try {
                            DELIVERED_MULTIPLES.put(UUID.fromString(e.getKey()), e.getValue().getAsInt());
                        } catch (IllegalArgumentException ignored) {
                            // 损坏的 uuid 键跳过
                        }
                    }
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to load compensation settings", e);
        }
    }
}
