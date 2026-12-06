package com.cowboymod.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.DurableOutbox;
import com.kghua.npcai.webbridge.WebBridge;

import java.io.IOException;
import java.util.List;

/** World-scoped durable outbox; only game.endAck is a business confirmation. */
public final class KRewardQueue {
    public record Entry(String roundId, String winner, List<String> players) {}
    private static DurableOutbox outbox;
    private static boolean warned;
    static { NpcAiPaths.registerResetHook(KRewardQueue::resetCache); }
    private KRewardQueue() {}

    private static synchronized void resetCache() { outbox = null; warned = false; }
    private static DurableOutbox store() {
        if (outbox == null) outbox = new DurableOutbox(NpcAiPaths.resolve("kreward_pending.json"), item -> {
            if (!item.has("roundId") || !item.get("roundId").isJsonPrimitive()
                    || !item.getAsJsonPrimitive("roundId").isString())
                throw new IllegalArgumentException("Invalid round identity");
            String id = item.get("roundId").getAsString();
            JsonArray players = item.getAsJsonArray("players");
            if (id.isBlank() || players == null || players.isEmpty()) throw new IllegalArgumentException("Invalid round");
            for (JsonElement p : players) if (!p.isJsonPrimitive() || !p.getAsJsonPrimitive().isString()
                    || p.getAsString().isBlank()) throw new IllegalArgumentException("Invalid player");
            if (item.has("winner") && (!item.get("winner").isJsonPrimitive()
                    || !item.getAsJsonPrimitive("winner").isString())) throw new IllegalArgumentException("Invalid winner");
            return id;
        });
        return outbox;
    }

    public static synchronized boolean enqueue(String roundId, String winner, List<String> players) {
        if (roundId == null || roundId.isBlank() || players == null || players.isEmpty()) return false;
        try {
            store().enqueue(toData(new Entry(roundId, winner, List.copyOf(players))));
            flush();
            return true;
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("[K币] game.end持久入队失败；没有声称已发放，必须核对本局 {}", roundId, e);
            return false;
        }
    }

    public static synchronized boolean ack(String roundId) {
        if (roundId == null || roundId.isBlank()) return false;
        try { return store().acknowledge(roundId); }
        catch (IOException e) { NpcAiLog.LOGGER.error("[K币] ACK落盘失败，保留重试", e); return false; }
    }

    public static synchronized int pendingCount() {
        try { return store().pendingCount(); }
        catch (IOException e) { NpcAiLog.LOGGER.error("[K币] 队列读取失败，已封闭", e); return -1; }
    }

    public static synchronized void flush() {
        if (!WebBridge.isReady()) return;
        if (!WebBridge.peerSupportsAck("game.endAck")) {
            if (!warned) NpcAiLog.LOGGER.error("[K币] 网站缺少game.endAck能力，暂停发送并保留全部事件；请升级网站");
            warned = true;
            return;
        }
        warned = false;
        try {
            store().dispatchDue(WebBridge.isReady(), WebBridge.peerSupportsAck("game.endAck"),
                System.nanoTime() / 1_000_000L, 4,
                (data, sent, failed) -> WebBridge.sendTracked(envelope(data), sent, failed),
                err -> NpcAiLog.LOGGER.warn("[K币] game.end发送失败，保留待业务ACK: {}", err.toString()));
        } catch (IOException e) { NpcAiLog.LOGGER.error("[K币] 队列读取失败，已封闭", e); }
    }

    private static JsonObject toData(Entry entry) {
        JsonObject data = new JsonObject();
        data.addProperty("roundId", entry.roundId());
        if (entry.winner() != null && !entry.winner().isBlank()) data.addProperty("winner", entry.winner());
        JsonArray players = new JsonArray();
        entry.players().forEach(players::add);
        data.add("players", players);
        return data;
    }
    private static JsonObject envelope(JsonObject data) {
        JsonObject ev = new JsonObject(), body = new JsonObject();
        ev.addProperty("type", "event");
        body.addProperty("type", "game.end");
        body.add("data", data);
        ev.add("event", body);
        return ev;
    }
    public static JsonObject toEnvelope(Entry entry) { return envelope(toData(entry)); }
}
