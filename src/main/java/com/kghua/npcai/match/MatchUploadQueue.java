package com.kghua.npcai.match;

import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.DurableOutbox;
import com.kghua.npcai.webbridge.WebBridge;

import java.io.IOException;

/**
 * 战绩上报磁盘队列（3.2.5 / W4；基于 DurableOutbox 实现世界级持久去重与退避重试）。
 *
 * <p>局终定稿 → 同步原子落盘 npctalltome/match_pending.json 再发送：
 * - 兼容既有 v1 `{items:[{roundId, round}]}` 文件，迁移保存为 format 2（含永久 `completed` 凭据）；
 * - 不再按 128 局阈值丢弃最早局；损坏文件失败封闭且不覆盖；
 * - 仅收到网站 `game.matchAck`（`round_id` 幂等）落盘确认后移除，连接不断但丢 ACK 也会退避重发。
 */
public final class MatchUploadQueue {

    private static DurableOutbox outbox;

    static {
        NpcAiPaths.registerResetHook(MatchUploadQueue::resetCache);
    }

    private MatchUploadQueue() {}

    private static synchronized void resetCache() {
        outbox = null;
    }

    private static DurableOutbox store() {
        if (outbox == null) {
            outbox = new DurableOutbox(NpcAiPaths.resolve("match_pending.json"), item -> {
                if (!item.has("roundId") || !item.get("roundId").isJsonPrimitive()
                        || !item.getAsJsonPrimitive("roundId").isString()) {
                    throw new IllegalArgumentException("Invalid match roundId");
                }
                String rid = item.get("roundId").getAsString();
                if (rid.isBlank() || !item.has("round") || !item.get("round").isJsonObject()) {
                    throw new IllegalArgumentException("Invalid match entry");
                }
                return rid;
            });
        }
        return outbox;
    }

    /** 局终定稿入队：同步落盘并触发发送；返回 false 表示参数非法或持久化/队列损坏失败。 */
    public static synchronized boolean enqueue(JsonObject roundData) {
        if (roundData == null || !roundData.has("roundId") || !roundData.get("roundId").isJsonPrimitive()
                || !roundData.getAsJsonPrimitive("roundId").isString()) {
            NpcAiLog.LOGGER.error("[战绩] 上报数据缺 roundId，已丢弃");
            return false;
        }
        String roundId = roundData.get("roundId").getAsString();
        if (roundId.isBlank()) {
            NpcAiLog.LOGGER.error("[战绩] 上报数据 roundId 为空，已丢弃");
            return false;
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("roundId", roundId);
        entry.add("round", roundData.deepCopy());
        try {
            store().enqueue(entry);
            flush();
            return true;
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("[战绩] 战绩持久入队失败，保留原队列以待核对: {}", roundId, e);
            return false;
        }
    }

    /** 网站落库成功的回执 → 移除条目并持久 completed 凭据；未知/重复/空白 roundId 返回 false。 */
    public static synchronized boolean ack(String roundId) {
        if (roundId == null || roundId.isBlank()) return false;
        try {
            return store().acknowledge(roundId);
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("[战绩] game.matchAck 落盘失败，保留待确认: {}", roundId, e);
            return false;
        }
    }

    public static synchronized int pendingCount() {
        try {
            return store().pendingCount();
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("[战绩] 战绩队列读取失败，已封闭", e);
            return -1;
        }
    }

    /** 重连就绪与周期心跳：按 2s..60s 退避限量重发未确认战绩。 */
    public static synchronized void flush() {
        if (!WebBridge.isReady()) return;
        try {
            store().dispatchDue(WebBridge.isReady(), true, System.nanoTime() / 1_000_000L, 4,
                (entry, sent, failed) -> {
                    JsonObject out = new JsonObject();
                    out.addProperty("type", "event");
                    JsonObject ev = new JsonObject();
                    ev.addProperty("type", "game.match");
                    ev.add("data", entry.getAsJsonObject("round").deepCopy());
                    out.add("event", ev);
                    return WebBridge.sendTracked(out, sent, failed);
                },
                err -> NpcAiLog.LOGGER.warn("[战绩] 发送失败，保留待 game.matchAck: {}", err.toString()));
        } catch (IOException e) {
            NpcAiLog.LOGGER.error("[战绩] 战绩队列读取失败，已封闭", e);
        }
    }
}
