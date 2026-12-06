package com.kghua.npcai.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 小脑明细记录（随世界存档隔离）。
 */
public class CerebellumDetailStore {
    public static final int MAX_ENTRIES = 200;

    public static final String KIND_CIVILIAN_SELF_KILL = "CIVILIAN_SELF_KILL";
    public static final String KIND_KILLER_TEAMKILL = "KILLER_TEAMKILL";
    public static final String KIND_KILLER_TEAMKILL_GRENADE = "KILLER_TEAMKILL_GRENADE";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static List<JsonObject> entries = null;
    private static int nextSeq = 1;

    static {
        NpcAiPaths.registerResetHook(CerebellumDetailStore::resetCache);
    }

    private CerebellumDetailStore() {}

    private static Path file() {
        return NpcAiPaths.resolve("cerebellum_details.json");
    }

    private static synchronized void resetCache() {
        entries = null;
        nextSeq = 1;
    }

    /** 追加一条明细：小脑玩家 player + 方式 kind + 被小脑玩家（victimUuid/victimName 可为空） */
    public static synchronized void add(UUID playerUuid, String playerName, String kind, UUID victimUuid, String victimName) {
        ensureLoaded();
        JsonObject e = new JsonObject();
        e.addProperty("seq", nextSeq++);
        e.addProperty("at", System.currentTimeMillis());
        e.addProperty("playerUuid", playerUuid.toString());
        e.addProperty("playerName", playerName);
        e.addProperty("kind", kind);
        e.addProperty("victimUuid", victimUuid == null ? "" : victimUuid.toString());
        e.addProperty("victimName", victimName == null ? "" : victimName);
        entries.add(e);
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(0);
        }
        save();
    }

    /** 全部明细（旧→新），不可变拷贝 */
    public static synchronized List<JsonObject> getAll() {
        ensureLoaded();
        List<JsonObject> copy = new ArrayList<>(entries.size());
        for (JsonObject e : entries) {
            copy.add(e.deepCopy());
        }
        return Collections.unmodifiableList(copy);
    }

    private static void save() {
        JsonObject root = new JsonObject();
        root.addProperty("nextSeq", nextSeq);
        JsonArray arr = new JsonArray();
        for (JsonObject e : entries) {
            arr.add(e.deepCopy());
        }
        root.add("entries", arr);
        AtomicFiles.writeStringAsync(file(), GSON.toJson(root), "cerebellum_details");
    }

    private static void ensureLoaded() {
        if (entries != null) return;
        entries = new ArrayList<>();
        try {
            Path f = file();
            if (Files.exists(f)) {
                JsonObject root = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
                nextSeq = root.has("nextSeq") ? root.get("nextSeq").getAsInt() : 1;
                if (root.has("entries")) {
                    for (JsonElement el : root.getAsJsonArray("entries")) {
                        if (el.isJsonObject()) entries.add(el.getAsJsonObject());
                    }
                }
            }
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("Failed to load cerebellum details", e);
        }
    }
}
