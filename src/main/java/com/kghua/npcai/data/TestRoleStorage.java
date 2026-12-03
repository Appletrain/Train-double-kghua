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
 * 测试角色存储：&lt;游戏目录&gt;/npctalltome/test_roles.json。
 * 结构：{ "version": 1, "entries": [ {id, roleId, chance, startMs, endMs, createdBy, createdAt} ] }
 * 只存当天窗口；加载时丢弃坏条目（概率越界、时间倒置、角色为空）。
 */
public class TestRoleStorage {
    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("test_roles.json");
    private static final List<TestRoleEntry> ENTRIES = new ArrayList<>();
    private static boolean loaded = false;

    public static List<TestRoleEntry> getAll() {
        ensureLoaded();
        return new ArrayList<>(ENTRIES);
    }

    public static void add(TestRoleEntry entry) {
        ensureLoaded();
        if (entry == null || !entry.isValid()) return;
        ENTRIES.add(entry);
        save();
    }

    public static boolean remove(String id) {
        ensureLoaded();
        if (id == null) return false;
        boolean removed = ENTRIES.removeIf(e -> id.equals(e.id()));
        if (removed) save();
        return removed;
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            JsonArray arr = new JsonArray();
            for (TestRoleEntry e : ENTRIES) {
                arr.add(e.toJson());
            }
            root.add("entries", arr);
            Files.writeString(FILE, new GsonBuilder().setPrettyPrinting().create().toJson(root));
        } catch (IOException e) {
            NpcAiMod.LOGGER.error("Failed to save test roles", e);
        }
    }

    private static void ensureLoaded() {
        if (loaded) return;
        load();
        loaded = true;
    }

    private static void load() {
        try {
            if (!Files.exists(FILE)) return;
            JsonElement rootEl = JsonParser.parseString(Files.readString(FILE));
            if (!rootEl.isJsonObject()) return;
            JsonObject root = rootEl.getAsJsonObject();
            if (!root.has("entries") || !root.get("entries").isJsonArray()) return;
            for (JsonElement el : root.getAsJsonArray("entries")) {
                if (!el.isJsonObject()) continue;
                TestRoleEntry entry = TestRoleEntry.fromJson(el.getAsJsonObject());
                if (entry != null && entry.isValid()) {
                    ENTRIES.add(entry);
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("Failed to load test roles", e);
        }
    }
}
