package com.kghua.npcai.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 问卷绑定邮箱的持久化存储（随世界存档隔离）。
 */
public class MailBindingStorage {
    private static Binding current = new Binding();
    private static boolean loaded = false;
    private static boolean failed = false;
    private static Binding persisted = new Binding();

    static {
        NpcAiPaths.registerResetHook(MailBindingStorage::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("mail_binding.json");
    }

    private static synchronized void resetCache() {
        current = new Binding();
        persisted = new Binding();
        loaded = false;
        failed = false;
    }

    public static class Binding {
        /** Legacy bindings have no trustworthy per-recipient sendOnce receipts. */
        public int deliveryVersion = 0;
        public long boundAt = 0;
        public String questionnaireId = "";
        public String title = "";
        public String content = "";
        public int[] cards = new int[4];
        public int lotteryCount = 0;
        public long endAt = 0;
        /** 已自动发送过的玩家标识（新记录存 UUID，兼容旧记录的玩家名） */
        public final Set<String> mailedPlayers = new HashSet<>();

        public boolean hasMailed(UUID uuid, String playerName) {
            if (uuid != null && mailedPlayers.contains(uuid.toString())) return true;
            if (playerName != null && !playerName.isBlank()) {
                for (String s : mailedPlayers) {
                    if (s.equalsIgnoreCase(playerName)) return true;
                }
            }
            return false;
        }

        public void markMailed(UUID uuid, String playerName) {
            if (uuid != null) mailedPlayers.add(uuid.toString());
            else if (playerName != null && !playerName.isBlank()) mailedPlayers.add(playerName);
        }

        public Binding copy() {
            Binding result = new Binding();
            result.deliveryVersion = deliveryVersion;
            result.boundAt = boundAt;
            result.questionnaireId = questionnaireId;
            result.title = title;
            result.content = content;
            result.cards = cards.clone();
            result.lotteryCount = lotteryCount;
            result.endAt = endAt;
            result.mailedPlayers.addAll(mailedPlayers);
            return result;
        }

        public void clear() {
            questionnaireId = "";
            title = "";
            content = "";
            cards = new int[4];
            lotteryCount = 0;
            endAt = 0;
            mailedPlayers.clear();
        }
    }

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    public static synchronized void load() {
        loaded = true;
        failed = false;
        current = new Binding();
        persisted = new Binding();
        try {
            Path f = file();
            if (Files.notExists(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
            String text = Files.readString(f, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
            Binding b = new Binding();
            b.deliveryVersion = obj.has("deliveryVersion") ? obj.get("deliveryVersion").getAsBigDecimal().intValueExact() : 0;
            b.boundAt = obj.has("boundAt") ? obj.get("boundAt").getAsBigDecimal().longValueExact() : 0;
            b.questionnaireId = obj.has("questionnaireId") ? obj.get("questionnaireId").getAsString() : "";
            b.title = obj.has("title") ? obj.get("title").getAsString() : "";
            b.content = obj.has("content") ? obj.get("content").getAsString() : "";
            if (obj.has("cards")) {
                JsonArray cardArray = obj.getAsJsonArray("cards");
                if (cardArray.size() != 4) throw new IllegalArgumentException("Invalid binding card array");
                for (int i = 0; i < 4; i++) b.cards[i] = cardArray.get(i).getAsBigDecimal().intValueExact();
            }
            b.lotteryCount = obj.has("lotteryCount") ? obj.get("lotteryCount").getAsBigDecimal().intValueExact() : 0;
            b.endAt = obj.has("endAt") ? obj.get("endAt").getAsBigDecimal().longValueExact() : 0;
            if (obj.has("mailedPlayers")) {
                for (var e : obj.getAsJsonArray("mailedPlayers")) b.mailedPlayers.add(e.getAsString());
            }
            if (b.deliveryVersion < 0 || b.deliveryVersion > 1 || b.boundAt < 0
                    || b.endAt < 0 || b.lotteryCount < 0)
                throw new IllegalArgumentException("Invalid mail binding metadata");
            if (!b.questionnaireId.isEmpty()) UUID.fromString(b.questionnaireId);
            com.kghua.npcai.mailbridge.MailBridge.validateAttachments(b.cards);
            current = b;
            persisted = b.copy();
        } catch (Exception e) {
            failed = true;
            NpcAiLog.LOGGER.error("Failed to load mail binding; writes disabled", e);
        }
    }

    public static synchronized boolean save() {
        ensureLoaded();
        return replace(current.copy());
    }

    public static synchronized boolean replace(Binding candidate) {
        ensureLoaded();
        if (failed) return false;
        try {
            Binding b = candidate;
            JsonObject obj = new JsonObject();
            obj.addProperty("deliveryVersion", b.deliveryVersion);
            obj.addProperty("boundAt", b.boundAt);
            obj.addProperty("questionnaireId", b.questionnaireId);
            obj.addProperty("title", b.title);
            obj.addProperty("content", b.content);
            JsonArray cardsJson = new JsonArray();
            for (int c : b.cards) cardsJson.add(c);
            obj.add("cards", cardsJson);
            obj.addProperty("lotteryCount", b.lotteryCount);
            obj.addProperty("endAt", b.endAt);
            JsonArray mailed = new JsonArray();
            for (String n : b.mailedPlayers) mailed.add(n);
            obj.add("mailedPlayers", mailed);
            AtomicFiles.writeString(file(), obj.toString());
            current = candidate.copy();
            persisted = candidate.copy();
            return true;
        } catch (IOException e) {
            current = persisted.copy();
            loaded = false; // A replacement followed by a cleanup failure must reload the disk result.
            NpcAiLog.LOGGER.error("Failed to save mail binding", e);
            return false;
        }
    }

    public static synchronized Binding get() {
        ensureLoaded();
        if (failed) throw new IllegalStateException("Mail binding store is corrupt/unavailable");
        return current;
    }
}
