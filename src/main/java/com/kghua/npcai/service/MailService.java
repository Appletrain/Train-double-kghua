package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.MailRecord;
import com.kghua.npcai.data.MailStorage;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.mailbridge.MailBridge;
import com.kghua.npcai.mailbridge.MailDeliveryStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 邮件服务（网站 mail.* 与 habitrain 邮箱互通）：
 * - inbox/unreadCount 走 LocalMailboxStore.load（无副作用，绝不走 MailService.list —— 它会把未读置为已读）
 * - claim/claimAll 玩家必须在线（habitrain 领取机制在线执行）
 * - publish 复刻 NpcAiMod.sendMailToPlayers：投递在线目标 + 落 MailRecord 发布记录
 *
 * <p>2.6.1（09-17）：投递侧的 habitrain 直连已改走作者 API（见 MailBridge）。
 * 本类剩下的三处直连是作者文档 §12「有意不暴露」的，不在迁移范围内：
 * 邮件**读取**（LocalMailboxStore.load，API 只给发信不给读信）、
 * 邮件**领取**（habitrain MailService.claim/claimAll，我们不代领）、
 * 就绪判断已换成 HabiLotteryApi.isReady()。
 */
public final class MailService {

    private MailService() {}

    /** 收件箱（离线可读）：{mails:[{id,sender,title,content,read,claimed,sentAt,expiresAt,expired}]} */
    public static JsonObject inbox(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        JsonArray arr = new JsonArray();
        try {
            if (HabiLotteryApi.isReady()) {
                long now = System.currentTimeMillis();
                List<LotteryOperations.Message> mails = LotteryOperations.current().inbox(uuid);
                for (int i = mails.size() - 1; i >= 0; i--) { // 新→旧（文件按投递顺序追加）
                    LotteryOperations.Message m = mails.get(i);
                    JsonObject o = new JsonObject();
                    o.addProperty("id", m.id());
                    o.addProperty("sender", m.sender());
                    o.addProperty("title", m.title());
                    o.addProperty("content", m.content());
                    o.addProperty("read", m.read());
                    o.addProperty("claimed", m.claimed());
                    o.addProperty("sentAt", m.sentAt());
                    o.addProperty("expiresAt", m.expiresAt());
                    o.addProperty("expired", m.expiresAt() > 0 && now > m.expiresAt());
                    arr.add(o);
                }
            }
        } catch (Throwable e) {
            NpcAiLog.LOGGER.warn("MailService: failed to load inbox for {}", gameId, e);
        }
        JsonObject r = new JsonObject();
        r.add("mails", arr);
        return r;
    }

    /** 未读红点数（离线可读，与 MailBridge.getUnreadCount 同口径） */
    public static JsonObject unreadCount(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        int count = 0;
        ServerPlayer online = server.getPlayerList().getPlayerByName(gameId);
        if (online != null) {
            count = MailBridge.getUnreadCount(online);
        } else {
            try {
                if (HabiLotteryApi.isReady()) {
                    long now = System.currentTimeMillis();
                    for (LotteryOperations.Message m : LotteryOperations.current().inbox(OfflineUuid.of(gameId))) {
                        if (m.claimed() || m.read()) continue;
                        if (m.expiresAt() > 0 && now > m.expiresAt()) continue;
                        count++;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        r.addProperty("count", count);
        return r;
    }

    /** 领取单封邮件（玩家必须在线，habitrain 领取机制在线执行） */
    public static JsonObject claim(MinecraftServer server, String gameId, String mailId) throws WebException {
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            throw new WebException("E_OFFLINE", "领取需要登录游戏");
        }
        boolean ok = false;
        try {
            ok = LotteryOperations.current().claim(player, mailId);
        } catch (Throwable e) {
            NpcAiLog.LOGGER.error("MailService: claim failed for {}", gameId, e);
        }
        JsonObject r = new JsonObject();
        r.addProperty("claimed", ok);
        return r;
    }

    /** 一键领取（玩家必须在线） */
    public static JsonObject claimAll(MinecraftServer server, String gameId) throws WebException {
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            throw new WebException("E_OFFLINE", "领取需要登录游戏");
        }
        int count = 0;
        try {
            count = LotteryOperations.current().claimAll(player);
        } catch (Throwable e) {
            NpcAiLog.LOGGER.error("MailService: claimAll failed for {}", gameId, e);
        }
        JsonObject r = new JsonObject();
        r.addProperty("claimed", count);
        return r;
    }

    /**
     * Stable-ID administrator publication. The record is durable before recipient intents;
     * card attachments remain in Lottery mail until claimed, K-coins use a separately ACKed outbox.
     */
    /** Legacy web entry cannot safely create a mutation without a stable request identity. */
    public static JsonObject publish(MinecraftServer server, String adminName, String title, String content,
            int[] cards, int lotteryCount, int kcoins, long startAt, long expiresAt, int sendMode, List<String> playerNames)
            throws WebException {
        throw new WebException("E_VALIDATION", "mail.publish 必须提供稳定 operationId，请升级网站");
    }

    public static JsonObject publish(MinecraftServer server, String adminName, String title, String content,
            int[] cards, int lotteryCount, int kcoins, long startAt, long expiresAt, int sendMode,
            List<String> playerNames, String operationId) throws WebException {
        if (operationId == null || operationId.isBlank() || operationId.length() > 256)
            throw new WebException("E_VALIDATION", "mail.publish 必须提供稳定 operationId");
        if (sendMode < 0 || sendMode > 2 || title == null || title.trim().isEmpty()
                || kcoins < 0 || kcoins > 100000 || lotteryCount < 0 || startAt < 0 || expiresAt < 0
                || expiresAt > 0 && startAt > expiresAt)
            throw new WebException("E_VALIDATION", "邮件参数无效");
        try { MailBridge.validateAttachments(cards); }
        catch (IllegalArgumentException failure) { throw new WebException("E_VALIDATION", failure.getMessage()); }
        MailRecord record = new MailRecord(UUID.nameUUIDFromBytes(("mail.publish:" + operationId).getBytes(StandardCharsets.UTF_8)));
        record.setTitle(title.trim());
        record.setContent(content == null ? "" : content);
        record.setCards(cards == null ? new int[4] : cards.clone());
        record.setLotteryCount(lotteryCount);
        record.setKcoins(kcoins);
        record.setSendMode(sendMode);
        record.setPlayerNames(playerNames == null ? List.of() : playerNames);
        record.setStartAt(startAt);
        record.setEndAt(expiresAt);
        // Canonical request fingerprint excludes time and delivery projection.
        JsonObject parameters = record.toJson();
        parameters.remove("sentAt");
        parameters.remove("deliveredPlayers");
        parameters.addProperty("sender", adminName);
        String digest = MailDeliveryStore.parametersDigest(parameters.toString());
        MailRecord existing;
        try { existing = MailStorage.get(record.getId()); }
        catch (RuntimeException failure) { throw new WebException("E_INTERNAL", "邮件记录不可读，已拒绝投递"); }
        record.setSentAt(System.currentTimeMillis());
        if (!MailStorage.savePublication(record, adminName, digest))
            throw new WebException("E_CONFLICT", "邮件操作ID冲突或发布记录保存失败");
        if (existing != null) record = existing;
        int count = 0;
        Set<UUID> seen = new HashSet<>();
        if (record.isActive()) {
            if (sendMode == 1) {
                for (String name : record.getPlayerNames()) {
                    if (name == null || name.isBlank()) continue;
                    ServerPlayer online = server.getPlayerList().getPlayerByName(name);
                    UUID uuid = online != null ? online.getUUID() : OfflineUuid.of(name);
                    String canonicalName = online != null ? online.getName().getString() : name.trim();
                    if (seen.add(uuid) && deliverRecord(record, uuid, canonicalName)) count++;
                }
            } else {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (record.shouldSendTo(player.getName().getString())
                            && deliverRecord(record, player.getUUID(), player.getName().getString())) count++;
                }
            }
        }
        JsonObject result = new JsonObject();
        result.addProperty("sent", count);
        result.addProperty("id", record.getId().toString());
        result.addProperty("operationId", operationId);
        // Every send remains owned by a durable publication even if a recipient intent write fails.
        result.addProperty("publicationSaved", true);
        // sent counts only locally confirmed mail + durable K-coin enqueue, never website business ACK.
        return result;
    }

    /** All publication entry points, retries and login catch-up share this frozen recipient intent. */
    public static boolean deliverRecord(MailRecord record, UUID uuid, String name) {
        if (record.hasDeliveredPlayer(uuid, name)) return true;
        try {
            if (!record.isActive()) return false;
            MailDeliveryStore store = MailBridge.deliveryStore();
            String operation = record.getId().toString();
            // A later online/index lookup must not change an already frozen offline recipient.
            for (MailDeliveryStore.Intent intent : store.snapshot()) {
                if (intent.payload().operationId().equals(operation)
                        && intent.payload().gameId().equalsIgnoreCase(name)) {
                    uuid = intent.payload().recipient();
                    name = intent.payload().gameId();
                    break;
                }
            }
            if (store.find(operation, uuid) == null) {
                String sender = MailStorage.deliverySender(record);
                MailBridge.validateAttachments(record.getCards());
                MailDeliveryStore.Payload payload = new MailDeliveryStore.Payload(operation, uuid, name,
                    sender == null ? "系统" : sender, record.getTitle(), record.getContent(), record.getStartAt(),
                    record.getEndAt(), record.getCards(), record.getLotteryCount(), record.getKcoins(), "");
                if (sender == null) {
                    store.reconcile(payload, "Legacy publication has no trustworthy sendOnce receipt");
                    return false;
                }
                store.prepare(payload);
            }
            boolean delivered = MailBridge.retry(operation, uuid);
            if (delivered) {
                record.addDeliveredPlayer(uuid, name);
                if (!MailStorage.save(record)) {
                    record.getDeliveredPlayers().remove(uuid.toString());
                    NpcAiLog.LOGGER.warn("Delivery confirmed but mail record projection failed: {}", operation);
                }
            }
            return delivered;
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.error("Mail intent failed/retained for {} / {}", record.getId(), uuid, failure);
            return false;
        }
    }

    public static void retryPublished(MinecraftServer server) {
        for (MailRecord record : MailStorage.loadAll()) {
            if (!record.isActive()) continue;
            Set<UUID> seen = new HashSet<>();
            if (record.getSendMode() == 1) {
                for (String name : record.getPlayerNames()) {
                    if (name == null || name.isBlank()) continue;
                    ServerPlayer player = server.getPlayerList().getPlayerByName(name);
                    UUID uuid = player == null ? OfflineUuid.of(name) : player.getUUID();
                    if (seen.add(uuid)) deliverRecord(record, uuid, player == null ? name.trim() : player.getName().getString());
                }
            } else {
                for (ServerPlayer player : server.getPlayerList().getPlayers())
                    if (record.shouldSendTo(player.getName().getString()))
                        deliverRecord(record, player.getUUID(), player.getName().getString());
            }
        }
    }

    /**
     * 绑定问卷邮件（发送模式3，与游戏内 BindMailQuestionnairePacket 逻辑一致）：
     * questionnaireId 为空 = 解除绑定；非空 = 校验问卷存在后写入模板快照，
     * 换绑其他问卷时清空已发记录（每个玩家只发一次）。玩家首次提交问卷后自动发送。
     */
    public static JsonObject bindQuestionnaire(MinecraftServer server, String adminName,
            String questionnaireId, String title, String content, int[] cards,
            int lotteryCount, long endAt) throws WebException {
        MailBindingStorage.Binding binding = MailBindingStorage.get().copy();
        if (lotteryCount < 0 || endAt < 0) throw new WebException("E_VALIDATION", "问卷邮件参数无效");
        if (questionnaireId == null || questionnaireId.trim().isEmpty()) {
            binding.clear();
            if (!MailBindingStorage.replace(binding)) throw new WebException("E_INTERNAL", "解绑保存失败");
            JsonObject r = new JsonObject();
            r.addProperty("bound", false);
            return r;
        }
        UUID qid;
        try {
            qid = UUID.fromString(questionnaireId.trim());
        } catch (IllegalArgumentException e) {
            throw new WebException("E_VALIDATION", "问卷ID无效");
        }
        Questionnaire q = QuestionnaireStorage.get(qid);
        if (q == null) {
            throw new WebException("E_NOT_FOUND", "问卷不存在");
        }
        try { MailBridge.validateAttachments(cards); }
        catch (IllegalArgumentException failure) { throw new WebException("E_VALIDATION", failure.getMessage()); }
        if (!binding.questionnaireId.equals(qid.toString())) {
            binding.mailedPlayers.clear();
            binding.deliveryVersion = 1;
            binding.boundAt = System.currentTimeMillis();
        }
        binding.questionnaireId = qid.toString();
        binding.title = title == null ? "" : title.trim();
        binding.content = content == null ? "" : content;
        binding.cards = cards == null ? new int[4] : cards.clone();
        binding.lotteryCount = Math.max(0, lotteryCount);
        binding.endAt = endAt;
        if (!MailBindingStorage.replace(binding)) throw new WebException("E_INTERNAL", "绑定保存失败");
        JsonObject r = new JsonObject();
        r.addProperty("bound", true);
        r.addProperty("questionnaireId", qid.toString());
        r.addProperty("questionnaireTitle", q.getTitle());
        return r;
    }
}
