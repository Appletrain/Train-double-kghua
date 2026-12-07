package com.kghua.npcai.mailbridge;

import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.DurableOutbox;
import com.kghua.npcai.webbridge.WebBridge;

import java.io.IOException;

/** Only a precise mailId + gameId business ACK can clear a persisted reward event. */
public final class MailRewardQueue {
    public record Entry(String id, String gameId, String mailId, int coins) {}
    private static DurableOutbox outbox;
    private static boolean warned;
    static { NpcAiPaths.registerResetHook(MailRewardQueue::resetCache); }
    private MailRewardQueue() {}
    private static synchronized void resetCache() { outbox = null; warned = false; }
    private static String key(String gameId, String mailId) {
        return mailId.length() + ":" + mailId + gameId;
    }
    private static DurableOutbox store() {
        if (outbox == null) outbox = new DurableOutbox(NpcAiPaths.resolve("mail_reward_pending.json"), item -> {
            for (String field : new String[] {"gameId", "mailId"}) {
                if (!item.has(field) || !item.get(field).isJsonPrimitive()
                        || !item.getAsJsonPrimitive(field).isString())
                    throw new IllegalArgumentException("Invalid reward identity");
            }
            String gameId = item.get("gameId").getAsString(), mailId = item.get("mailId").getAsString();
            if (gameId.isBlank() || mailId.isBlank() || !item.has("coins")
                    || !item.get("coins").isJsonPrimitive() || !item.getAsJsonPrimitive("coins").isNumber()
                    || item.get("coins").getAsBigDecimal().intValueExact() <= 0)
                throw new IllegalArgumentException("Invalid reward");
            return key(gameId, mailId);
        });
        return outbox;
    }

    /** true means durably queued (or already confirmed), not website credited. */
    public static synchronized boolean enqueueAndSend(String gameId, String mailId, int coins) {
        if (gameId == null || gameId.isBlank() || mailId == null || mailId.isBlank() || coins <= 0) return false;
        JsonObject item = new JsonObject();
        item.addProperty("gameId", gameId);
        item.addProperty("mailId", mailId);
        item.addProperty("coins", coins);
        try {
            store().enqueue(item);
            flush();
            return true;
        } catch (Exception e) {
            NpcAiLog.LOGGER.error("[邮箱K币] 持久入队失败；保留投递意图以重试 ({}/{})", mailId, gameId, e);
            return false;
        }
    }

    public static synchronized boolean ack(String mailId, String gameId) {
        if (mailId == null || mailId.isBlank() || gameId == null || gameId.isBlank()) return false;
        try { return store().acknowledge(key(gameId, mailId)); }
        catch (IOException e) { NpcAiLog.LOGGER.error("[邮箱K币] ACK落盘失败，保留重试", e); return false; }
    }

    public static synchronized void flush() {
        if (!WebBridge.isReady()) return;
        if (!WebBridge.peerSupportsAck("mail.rewardAck")) {
            if (!warned) NpcAiLog.LOGGER.error("[邮箱K币] 网站缺少mail.rewardAck能力，暂停发送并保留全部事件；请升级网站");
            warned = true;
            return;
        }
        warned = false;
        try {
            store().dispatchDue(WebBridge.isReady(), WebBridge.peerSupportsAck("mail.rewardAck"),
                System.nanoTime() / 1_000_000L, 4, (data, sent, failed) -> {
                    JsonObject ev = new JsonObject(), body = new JsonObject();
                    ev.addProperty("type", "event");
                    body.addProperty("type", "mail.reward");
                    body.add("data", data);
                    ev.add("event", body);
                    return WebBridge.sendTracked(ev, sent, failed);
                }, err -> NpcAiLog.LOGGER.warn("[邮箱K币] 发送失败，保留待业务ACK: {}", err.toString()));
        } catch (IOException e) { NpcAiLog.LOGGER.error("[邮箱K币] 队列读取失败，已封闭", e); }
    }
}
