package com.kghua.npcai.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试角色存储：&lt;世界存档&gt;/npctalltome/test_roles.json。
 * 结构：{ "version": 1, "entries": [ {id, roleId, chance, startMs, endMs, createdBy, createdAt} ] }
 * 只存当天窗口；加载时丢弃坏条目（概率越界、时间倒置、角色为空）。
 */
public class TestRoleStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final List<TestRoleEntry> ENTRIES = new ArrayList<>();
    private static boolean loaded = false;

    static {
        NpcAiPaths.registerResetHook(TestRoleStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("test_roles.json");
    }

    private static synchronized void resetCache() {
        ENTRIES.clear();
        loaded = false;
    }

    public static synchronized List<TestRoleEntry> getAll() {
        ensureLoaded();
        return new ArrayList<>(ENTRIES);
    }

    public static synchronized void add(TestRoleEntry entry) {
        ensureLoaded();
        if (entry == null || !entry.isValid()) return;
        ENTRIES.add(entry);
        save();
    }

    public static synchronized boolean remove(String id) {
        ensureLoaded();
        if (id == null) return false;
        boolean removed = ENTRIES.removeIf(e -> id.equals(e.id()));
        if (removed) save();
        return removed;
    }

    private static void save() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            JsonArray arr = new JsonArray();
            for (TestRoleEntry e : ENTRIES) {
                arr.add(e.toJson());
            }
            root.add("entries", arr);
            AtomicFiles.writeString(file(), GSON.toJson(root));
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save test roles", e);
        }
    }

    private static void ensureLoaded() {
        if (loaded) return;
        load();
        loaded = true;
    }

    private static void load() {
        ENTRIES.clear();
        Path file = file();
        try {
            if (!Files.exists(file)) return;
            JsonElement rootEl = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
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
            NpcAiLog.LOGGER.error("Failed to load test roles", e);
        }
    }
}
