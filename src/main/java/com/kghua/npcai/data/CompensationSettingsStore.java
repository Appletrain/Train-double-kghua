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
import java.util.List;

/**
 * 被小脑补偿设置存储：补偿内容（四卡+抽奖）+ 离线待补发队列。
 * 文件：&lt;游戏目录&gt;/npctalltome/compensation_settings.json（"settings" + "pending" 两节）。
 */
public class CompensationSettingsStore {
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("compensation_settings.json");
    private static CompensationSettings settings = new CompensationSettings();
    private static final List<CompensationPending> PENDING = new ArrayList<>();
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
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to load compensation settings", e);
        }
    }
}
