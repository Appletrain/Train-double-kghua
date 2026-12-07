package com.kghua.npcai.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 问卷持久化存储（随世界存档隔离，带内存缓存与原子写回）。
 */
public class QuestionnaireStorage {
    private static final Map<UUID, Questionnaire> CACHE = new HashMap<>();
    private static final Map<UUID, Set<UUID>> HIDDEN_QUESTIONNAIRES = new HashMap<>();
    private static boolean loaded = false;
    private static boolean hiddenLoaded = false;

    static {
        NpcAiPaths.registerResetHook(QuestionnaireStorage::resetCache);
    }

    private static Path dir() {
        return NpcAiPaths.resolve("diaocha");
    }

    private static Path hiddenFile() {
        return dir().resolve("player_hidden.json");
    }

    private static synchronized void resetCache() {
        CACHE.clear();
        HIDDEN_QUESTIONNAIRES.clear();
        loaded = false;
        hiddenLoaded = false;
    }

    private static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        CACHE.clear();
        Path d = dir();
        if (!Files.exists(d)) return;
        try (var stream = Files.list(d)) {
            stream.filter(p -> p.toString().endsWith(".json") && !p.getFileName().toString().equals("player_hidden.json"))
                .forEach(p -> {
                    try {
                        String text = Files.readString(p, StandardCharsets.UTF_8);
                        JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
                        Questionnaire q = Questionnaire.fromJson(obj);
                        CACHE.put(q.getId(), q);
                    } catch (Exception e) {
                        NpcAiLog.LOGGER.warn("Failed to load questionnaire {}", p, e);
                    }
                });
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to list questionnaires", e);
        }
    }

    public static synchronized List<Questionnaire> loadAll() {
        ensureLoaded();
        List<Questionnaire> list = new ArrayList<>(CACHE.values());
        list.sort(Comparator.comparingLong(Questionnaire::getCreatedAt).reversed());
        return list;
    }

    public static synchronized Questionnaire get(UUID id) {
        if (id == null) return null;
        ensureLoaded();
        return CACHE.get(id);
    }

    public static synchronized boolean save(Questionnaire questionnaire) {
        if (questionnaire == null) return false;
        ensureLoaded();
        try {
            Path file = dir().resolve(questionnaire.getId() + ".json");
            AtomicFiles.writeString(file, questionnaire.toJson().toString());
            CACHE.put(questionnaire.getId(), questionnaire);
            return true;
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save questionnaire {}", questionnaire.getId(), e);
            return false;
        }
    }

    public static synchronized boolean delete(UUID id) {
        if (id == null) return false;
        ensureLoaded();
        try {
            Path file = dir().resolve(id + ".json");
            Files.deleteIfExists(file);
            CACHE.remove(id);
            return true;
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to delete questionnaire {}", id, e);
            return false;
        }
    }

    public static synchronized void hideForPlayer(UUID playerId, UUID questionnaireId) {
        ensureHiddenLoaded();
        HIDDEN_QUESTIONNAIRES.computeIfAbsent(playerId, k -> new HashSet<>()).add(questionnaireId);
        saveHidden();
    }

    public static synchronized boolean isHiddenForPlayer(UUID playerId, UUID questionnaireId) {
        ensureHiddenLoaded();
        return HIDDEN_QUESTIONNAIRES.getOrDefault(playerId, Collections.emptySet()).contains(questionnaireId);
    }

    public static synchronized List<Questionnaire> filterVisibleForPlayer(List<Questionnaire> list, UUID playerId) {
        ensureHiddenLoaded();
        Set<UUID> hidden = HIDDEN_QUESTIONNAIRES.getOrDefault(playerId, Collections.emptySet());
        List<Questionnaire> result = new ArrayList<>();
        for (Questionnaire q : list) {
            if (!hidden.contains(q.getId())) {
                result.add(q);
            }
        }
        return result;
    }

    private static void ensureHiddenLoaded() {
        if (hiddenLoaded) return;
        hiddenLoaded = true;
        HIDDEN_QUESTIONNAIRES.clear();
        Path hf = hiddenFile();
        if (!Files.exists(hf)) return;
        try {
            String text = Files.readString(hf, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                UUID playerId;
                try {
                    playerId = UUID.fromString(e.getKey());
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                Set<UUID> set = new HashSet<>();
                for (JsonElement el : e.getValue().getAsJsonArray()) {
                    try {
                        set.add(UUID.fromString(el.getAsString()));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                HIDDEN_QUESTIONNAIRES.put(playerId, set);
            }
        } catch (Exception e) {
            NpcAiLog.LOGGER.warn("Failed to load hidden questionnaires", e);
        }
    }

    private static void saveHidden() {
        try {
            JsonObject obj = new JsonObject();
            for (Map.Entry<UUID, Set<UUID>> e : HIDDEN_QUESTIONNAIRES.entrySet()) {
                JsonArray arr = new JsonArray();
                for (UUID id : e.getValue()) {
                    arr.add(id.toString());
                }
                obj.add(e.getKey().toString(), arr);
            }
            AtomicFiles.writeString(hiddenFile(), obj.toString());
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to save hidden questionnaires", e);
        }
    }

    public static synchronized boolean addResponse(UUID id, String playerName, List<String> answers) {
        return addResponse(id, null, playerName, answers);
    }

    public static synchronized boolean addResponse(UUID id, UUID playerUuid, String playerName, List<String> answers) {
        Questionnaire q = get(id);
        if (q == null) return false;
        Questionnaire.Response resp = new Questionnaire.Response(playerUuid, playerName, System.currentTimeMillis(), answers);
        q.getResponses().add(resp);
        if (!save(q)) {
            q.getResponses().remove(resp);
            return false;
        }
        return true;
    }

    /** 生成问卷导出的 Markdown 内容与文件名（不再写服务端文件，由客户端本地保存） */
    public static String[] exportToMarkdownText(Questionnaire q) {
        try {
            String fileName = q.getTitle().replaceAll("[^\\u4e00-\\u9fa5a-zA-Z0-9_-]", "_") + ".md";
            StringBuilder sb = new StringBuilder();
            sb.append("# ").append(q.getTitle()).append("\n\n");
            for (Questionnaire.Response r : q.getResponses()) {
                sb.append(r.playerName).append("\n");
                sb.append(formatTime(r.respondedAt)).append("\n");
                for (int i = 0; i < r.answers.size(); i++) {
                    sb.append(r.answers.get(i)).append("\n");
                }
                sb.append("\n");
            }
            return new String[]{fileName, sb.toString()};
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("Failed to build questionnaire export {}", q.getId(), e);
            return null;
        }
    }

    private static String formatTime(long millis) {
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
