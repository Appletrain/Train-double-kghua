package com.kghua.npcai.data;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * NPC管理员权限持久化存储（随世界存档隔离）。
 */
public class NpcAdminStorage {
    private static final Set<UUID> ADMINS = new HashSet<>();
    private static boolean loaded = false;

    static {
        NpcAiPaths.registerResetHook(NpcAdminStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("npc_admin.json");
    }

    private static synchronized void resetCache() {
        ADMINS.clear();
        loaded = false;
    }

    public static boolean isAdmin(UUID uuid) {
        ensureLoaded();
        return ADMINS.contains(uuid);
    }

    public static void addAdmin(UUID uuid) {
        ensureLoaded();
        if (ADMINS.add(uuid)) save();
    }

    public static void removeAdmin(UUID uuid) {
        ensureLoaded();
        if (ADMINS.remove(uuid)) save();
    }

    public static Set<UUID> getAllAdmins() {
        ensureLoaded();
        return new HashSet<>(ADMINS);
    }

    public static synchronized void load() {
        try {
            ADMINS.clear();
            Path f = file();
            if (!Files.exists(f)) {
                loaded = true;
                return;
            }
            String text = Files.readString(f);
            JsonArray arr = JsonParser.parseString(text).getAsJsonArray();
            for (JsonElement e : arr) {
                try {
                    ADMINS.add(UUID.fromString(e.getAsString()));
                } catch (IllegalArgumentException ignored) {}
            }
            loaded = true;
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to load NPC admin list", e);
        }
    }

    public static synchronized void save() {
        try {
            JsonArray arr = new JsonArray();
            for (UUID uuid : ADMINS) arr.add(uuid.toString());
            AtomicFiles.writeString(file(), new GsonBuilder().setPrettyPrinting().create().toJson(arr));
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save NPC admin list", e);
        }
    }

    private static void ensureLoaded() {
        if (!loaded) {
            load();
            loaded = true;
        }
    }
}
