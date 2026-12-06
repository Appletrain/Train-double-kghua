package com.kghua.npcai.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 地图组成员权限持久化存储（随世界存档隔离）。
 */
public class PlayerMapGroupStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Set<UUID> members = new HashSet<>();
    private static boolean loaded = false;
    private static boolean dirty = false;

    static {
        NpcAiPaths.registerResetHook(PlayerMapGroupStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("player_mapgroup.json");
    }

    private static synchronized void resetCache() {
        members.clear();
        loaded = false;
        dirty = false;
    }

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    public static synchronized void load() {
        loaded = true;
        try {
            Path f = file();
            if (!Files.exists(f)) {
                members = new HashSet<>();
                return;
            }
            String text = Files.readString(f, StandardCharsets.UTF_8);
            Set<UUID> loadedSet = GSON.fromJson(text, new TypeToken<Set<UUID>>(){}.getType());
            members = loadedSet != null ? new HashSet<>(loadedSet) : new HashSet<>();
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to load player map group storage", e);
            members = new HashSet<>();
        }
    }

    public static synchronized void save() {
        if (!dirty) return;
        try {
            AtomicFiles.writeString(file(), GSON.toJson(members));
            dirty = false;
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save player map group storage", e);
        }
    }

    public static synchronized boolean isMember(UUID playerId) {
        ensureLoaded();
        return members.contains(playerId);
    }

    public static synchronized void add(UUID playerId) {
        ensureLoaded();
        if (members.add(playerId)) {
            dirty = true;
            save();
        }
    }

    public static synchronized void remove(UUID playerId) {
        ensureLoaded();
        if (members.remove(playerId)) {
            dirty = true;
            save();
        }
    }

    public static void toggle(UUID playerId) {
        if (members.contains(playerId)) {
            remove(playerId);
        } else {
            add(playerId);
        }
    }
}
