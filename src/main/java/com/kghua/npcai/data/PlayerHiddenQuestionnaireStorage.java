package com.kghua.npcai.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 持久化存储每个玩家主动隐藏的问卷 UUID。
 * 隐藏仅对对应玩家生效，服务端不会删除问卷。
 */
public class PlayerHiddenQuestionnaireStorage {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static {
        NpcAiPaths.registerResetHook(PlayerHiddenQuestionnaireStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("hidden_questionnaires.json");
    }

    // player UUID string -> hidden questionnaire UUID set
    private static Map<String, Set<String>> data = new HashMap<>();
    private static boolean loaded = false;

    private static synchronized void resetCache() {
        data = new HashMap<>();
        loaded = false;
    }

    public static synchronized void load() {
        if (loaded) return;
        Path file = file();
        try {
            if (!Files.exists(file)) {
                data = new HashMap<>();
                loaded = true;
                return;
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, Set<String>> loadedData = GSON.fromJson(json, new TypeToken<Map<String, Set<String>>>() {}.getType());
            data = loadedData != null ? new HashMap<>(loadedData) : new HashMap<>();
            loaded = true;
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to load hidden questionnaires", e);
            data = new HashMap<>();
            loaded = true;
        }
    }

    public static synchronized void save() {
        try {
            AtomicFiles.writeString(file(), GSON.toJson(data));
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save hidden questionnaires", e);
        }
    }

    private static void ensureLoaded() {
        if (!loaded) {
            load();
        }
    }

    public static synchronized void hide(UUID playerId, UUID questionnaireId) {
        ensureLoaded();
        String key = playerId.toString();
        Set<String> set = data.computeIfAbsent(key, k -> new HashSet<>());
        if (set.add(questionnaireId.toString())) {
            save();
        }
    }

    static synchronized void syncHidden(UUID id, Set<String> hidden) throws java.io.IOException {
        ensureLoaded();
        var copy = new HashMap<>(data);
        copy.put(id.toString(), new HashSet<>(hidden));
        AtomicFiles.writeString(file(), GSON.toJson(copy));
        data = copy;
    }

    public static synchronized Set<UUID> getHidden(UUID playerId) {
        ensureLoaded();
        Set<String> set = data.getOrDefault(playerId.toString(), Collections.emptySet());
        Set<UUID> result = new HashSet<>();
        for (String s : set) {
            try {
                result.add(UUID.fromString(s));
            } catch (IllegalArgumentException e) {
                NpcAiLog.LOGGER.warn("Invalid hidden questionnaire UUID: {}", s);
            }
        }
        return result;
    }
}
