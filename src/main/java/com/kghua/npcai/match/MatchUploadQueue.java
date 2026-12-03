package com.kghua.npcai.match;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.WebBridge;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 战绩上报磁盘队列（3.2.5 / W4，照 CabinetBreakReporter 可靠投递范本）。
 *
 * <p>局终定稿 → 先落盘 npctalltome/match_pending.json 再发送：局终瞬间断网/服务器重启都不丢。
 * 网站把该局写入 match_* 三表（INSERT OR IGNORE，round_id 幂等）成功后回 game.matchAck，
 * 收到回执才从队列移除。未确认的条目在每次重连（hello_ok → WebBridge.addOnReady 钩子）
 * 全量重发——网站重复收同一 roundId 直接忽略，因此重复投递无害，只有真正落库才会止投。
 */
public final class MatchUploadQueue {

    private static final Path FILE = FabricLoader.getInstance()
        .getGameDir().resolve("npctalltome").resolve("match_pending.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 队列上限（128 局 ≈ 断网数天；超出丢最旧 + ERROR 日志人工核对——丢的是最早的那局） */
    private static final int MAX_PENDING = 128;

    private record Entry(String roundId, JsonObject round) {}

    private static final List<Entry> PENDING = new ArrayList<>();
    private static boolean loaded = false;

    private MatchUploadQueue() {}

    /** 局终定稿入队：落盘 + 立即尝试上报（同 roundId 覆盖防重入） */
    public static synchronized void enqueue(JsonObject roundData) {
        ensureLoaded();
        String roundId = roundData.has("roundId") ? roundData.get("roundId").getAsString() : "";
        if (roundId.isEmpty()) {
            NpcAiMod.LOGGER.error("[战绩] 上报数据缺 roundId，已丢弃");
            return;
        }
        for (int i = 0; i < PENDING.size(); i++) {
            if (PENDING.get(i).roundId().equals(roundId)) {
                PENDING.remove(i);
                break;
            }
        }
        if (PENDING.size() >= MAX_PENDING) {
            Entry dropped = PENDING.remove(0);
            NpcAiMod.LOGGER.error("[战绩] 待确认队列已满 {}，丢弃最旧一局 {}——需线下核对", MAX_PENDING, dropped.roundId());
        }
        Entry e = new Entry(roundId, roundData);
        PENDING.add(e);
        save();
        send(e);
    }

    /** 网站落库成功的回执 → 移除条目并落盘；未知/重复 roundId 返回 false（无害） */
    public static synchronized boolean ack(String roundId) {
        ensureLoaded();
        if (roundId == null || roundId.isEmpty()) return false;
        for (int i = 0; i < PENDING.size(); i++) {
            if (PENDING.get(i).roundId().equals(roundId)) {
                PENDING.remove(i);
                save();
                return true;
            }
        }
        return false;
    }

    /** 重连就绪：全量重发未确认条目（网站 round_id 幂等，重复收无害） */
    public static synchronized void flush() {
        ensureLoaded();
        if (PENDING.isEmpty()) return;
        for (Entry e : List.copyOf(PENDING)) {
            send(e);
        }
        NpcAiMod.LOGGER.info("[战绩] 重连补发 {} 局待确认战绩", PENDING.size());
    }

    // ---- 内部 ----

    private static void send(Entry e) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "event");
        JsonObject ev = new JsonObject();
        ev.addProperty("type", "game.match");
        ev.add("data", e.round());
        out.add("event", ev);
        if (!WebBridge.sendReliable(out)) {
            NpcAiMod.LOGGER.warn("[战绩] 网站未连接，{}（{} 名玩家）已落盘待重连补发",
                e.roundId(), e.round().has("players") ? e.round().getAsJsonArray("players").size() : 0);
        }
    }

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    private static void load() {
        loaded = true;
        try {
            if (!Files.exists(FILE)) return;
            JsonObject root = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray items = root.getAsJsonArray("items");
            if (items == null) return;
            for (JsonElement el : items) {
                try {
                    JsonObject o = el.getAsJsonObject();
                    String rid = o.get("roundId").getAsString();
                    JsonObject round = o.getAsJsonObject("round");
                    PENDING.add(new Entry(rid, round));
                } catch (Throwable ignored) {
                    // 单条坏数据跳过
                }
            }
            NpcAiMod.LOGGER.info("[战绩] 载入磁盘待确认队列 {} 局", PENDING.size());
        } catch (Throwable t) {
            NpcAiMod.LOGGER.error("[战绩] 载入待确认队列失败（按空队列继续）", t);
        }
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            JsonArray items = new JsonArray();
            for (Entry e : PENDING) {
                JsonObject o = new JsonObject();
                o.addProperty("roundId", e.roundId());
                o.add("round", e.round());
                items.add(o);
            }
            root.add("items", items);
            Files.writeString(FILE, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            NpcAiMod.LOGGER.error("[战绩] 落盘待确认队列失败（内存队列仍生效）", t);
        }
    }
}
