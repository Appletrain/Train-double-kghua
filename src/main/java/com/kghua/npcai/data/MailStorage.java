package com.kghua.npcai.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 管理员发布邮件记录的持久化存储（随世界存档隔离）。
 */
public class MailStorage {
    private static Path dir() {
        return NpcAiPaths.resolve("mails");
    }

    public static List<MailRecord> loadAll() {
        List<MailRecord> list = new ArrayList<>();
        try {
            Path d = dir();
            if (Files.notExists(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return list;
            try (var stream = Files.list(d)) {
                stream.filter(p -> p.toString().endsWith(".json"))
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed())
                    .forEach(p -> {
                        try {
                            String text = Files.readString(p, StandardCharsets.UTF_8);
                            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
                            list.add(parseRecord(obj));
                        } catch (Exception e) {
                            NpcAiLog.LOGGER.warn("Failed to load mail record {}", p, e);
                        }
                    });
            }
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to list mail records", e);
        }
        return list;
    }

    private static MailRecord parseRecord(JsonObject json) {
        if (json.has("cards")) {
            var cards = json.getAsJsonArray("cards");
            if (cards.size() != 4)
                throw new IllegalArgumentException("Mail record card array must contain exactly 4 entries");
            int[] amounts = new int[4];
            for (int i = 0; i < amounts.length; i++) amounts[i] = cards.get(i).getAsBigDecimal().intValueExact();
            com.kghua.npcai.mailbridge.MailBridge.validateAttachments(amounts);
        }
        for (String key : List.of("kcoins", "lotteryCount", "sendMode")) {
            if (!json.has(key)) continue;
            int value = json.get(key).getAsBigDecimal().intValueExact();
            if (value < 0 || key.equals("kcoins") && value > 100000 || key.equals("sendMode") && value > 2)
                throw new IllegalArgumentException("Invalid mail record " + key);
        }
        return MailRecord.fromJson(json);
    }

    public static boolean save(MailRecord record) {
        try {
            Path file = dir().resolve(record.getId().toString() + ".json");
            JsonObject json = record.toJson();
            if (!Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                JsonObject old = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String key : List.of("deliveryVersion", "deliverySender", "publicationDigest")) {
                    if (old.has(key)) json.add(key, old.get(key));
                }
            }
            AtomicFiles.writeString(file, json.toString());
            return true;
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("Failed to save mail record {}", record.getId(), e);
            return false;
        }
    }

    /** Persist publication before attempting any recipient; preserve metadata across delivery marks. */
    public static boolean savePublication(MailRecord record, String sender, String digest) {
        Path path = dir().resolve(record.getId() + ".json");
        try {
            if (!Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                JsonObject old = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
                return old.has("publicationDigest") && digest.equals(old.get("publicationDigest").getAsString());
            }
            JsonObject json = record.toJson();
            json.addProperty("deliveryVersion", 1);
            json.addProperty("deliverySender", sender);
            json.addProperty("publicationDigest", digest);
            AtomicFiles.writeString(path, json.toString());
            return true;
        } catch (Exception failure) {
            NpcAiLog.LOGGER.error("Failed persisting mail publication {}", record.getId(), failure);
            return false;
        }
    }

    public static MailRecord get(UUID id) {
        try {
            Path path = dir().resolve(id + ".json");
            if (Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
            return parseRecord(JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (Exception failure) {
            throw new IllegalStateException("Mail record unreadable: " + id, failure);
        }
    }

    /** Null denotes an old publication: unmarked old sends must not be blindly replayed. */
    public static String deliverySender(MailRecord record) {
        try {
            JsonObject json = JsonParser.parseString(Files.readString(dir().resolve(record.getId() + ".json"),
                StandardCharsets.UTF_8)).getAsJsonObject();
            return json.has("deliveryVersion") && json.get("deliveryVersion").getAsInt() == 1
                ? json.get("deliverySender").getAsString() : null;
        } catch (Exception failure) {
            throw new IllegalStateException("Mail publication metadata unreadable", failure);
        }
    }

    public static void delete(UUID id) {
        try {
            Path file = dir().resolve(id.toString() + ".json");
            Files.deleteIfExists(file);
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("Failed to delete mail record {}", id, e);
        }
    }
}
