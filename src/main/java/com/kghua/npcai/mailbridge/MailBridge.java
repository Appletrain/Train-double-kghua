package com.kghua.npcai.mailbridge;

import com.habitrain.lottery.api.player.HabiCardKind;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiMailApi;
import com.habitrain.lottery.mail.LocalMailboxStore;
import com.habitrain.lottery.mail.LocalMailboxStore.MailJson;
import com.habitrain.lottery.mail.MailComposeLimits;
import com.habitrain.lottery.mail.MailReward;
import com.habitrain.lottery.network.LotteryNetwork;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.service.RewardGranter;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.data.Questionnaire;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** World-scoped durable mail intents, pinned Lottery sendOnce, and separately ACKed K-coin events. */
public class MailBridge {

    private MailBridge() {}

    private static final Map<UUID, long[]> UNREAD_CACHE = new ConcurrentHashMap<>();
    private static final long UNREAD_CACHE_MS = 2000L;

    private static MailDeliveryStore deliveries;
    private static Path deliveryRoot;

    static {
        NpcAiPaths.registerResetHook(() -> {
            deliveries = null;
            deliveryRoot = null;
            UNREAD_CACHE.clear();
        });
    }

    public static synchronized MailDeliveryStore deliveryStore() {
        Path root = NpcAiPaths.root();
        if (deliveries == null || !root.equals(deliveryRoot)) {
            deliveryRoot = root;
            deliveries = new MailDeliveryStore(root.resolve("mail_delivery_intents.json"));
        }
        return deliveries;
    }

    public static void retryPending() {
        try {
            deliveryStore().retry(MailBridge::eligible, LotteryMailSender::sendOnce,
                MailRewardQueue::enqueueAndSend, 32);
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.error("Mail delivery retry retained pending intents", failure);
        }
    }

    static boolean eligible(MailDeliveryStore.Payload payload) {
        if (payload.questionnaireId().isEmpty()) return true;
        // Do not authorize from QuestionnaireStorage's mutable cache. A response must be on disk,
        // and a different UUID with the same display name is not proof for this recipient.
        try {
            Path file = NpcAiPaths.resolve("diaocha", payload.questionnaireId() + ".json");
            Questionnaire questionnaire = Questionnaire.fromJson(com.google.gson.JsonParser.parseString(
                java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject());
            if (!questionnaire.getId().toString().equals(payload.questionnaireId())) return false;
            for (Questionnaire.Response response : questionnaire.getResponses()) {
                if (response.playerUuid != null ? response.playerUuid.equals(payload.recipient())
                        : payload.gameId().equalsIgnoreCase(response.playerName)) return true;
            }
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.warn("Reward answer proof unavailable for {} / {}; intent remains waiting",
                payload.questionnaireId(), payload.recipient(), failure);
        }
        return false;
    }

    public static boolean retry(String operationId, UUID recipient) throws IOException {
        return deliveryStore().process(operationId, recipient, MailBridge::eligible,
            LotteryMailSender::sendOnce, MailRewardQueue::enqueueAndSend);
    }

    public static int getUnreadCount(ServerPlayer player) {
        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        long[] cached = UNREAD_CACHE.get(uuid);
        if (cached != null) {
            if (now < cached[2]) return 0;
            if (now - cached[1] < UNREAD_CACHE_MS) return (int) cached[0];
        }
        int count = 0;
        try {
            if (!HabiLotteryApi.isReady()) return 0;
            for (MailJson m : LocalMailboxStore.load(uuid)) {
                if (m.claimed) continue;
                if (m.read) continue;
                if (m.expiresAt > 0 && now > m.expiresAt) continue;
                count++;
            }
            UNREAD_CACHE.put(uuid, new long[]{count, now, 0L});
        } catch (Throwable e) {
            UNREAD_CACHE.put(uuid, new long[]{0L, now, Long.MAX_VALUE});
            NpcAiLog.LOGGER.debug("MailBridge: failed to count unread mails for {}, unread check disabled for this session",
                player.getName().getString(), e);
            return 0;
        }
        return count;
    }

    public static void invalidateUnread(UUID uuid) {
        if (uuid != null) {
            UNREAD_CACHE.remove(uuid);
        }
    }

    public static void validateAttachments(int[] cards) {
        if (cards == null) return;
        if (cards.length != 4) throw new IllegalArgumentException("身份卡附件必须为4项");
        long count = 0;
        for (int amount : cards) {
            if (amount < 0) throw new IllegalArgumentException("身份卡数量不能为负数");
            count += (amount + (long) MailComposeLimits.MAX_REWARD_AMOUNT - 1) / MailComposeLimits.MAX_REWARD_AMOUNT;
        }
        if (count > MailComposeLimits.MAX_REWARDS)
            throw new IllegalArgumentException("附件超过单封上限，未发送；请明确拆分邮件");
    }

    public static List<MailReward> buildFactionCardRewards(int[] cards) {
        validateAttachments(cards);
        List<MailReward> rewards = new ArrayList<>();
        if (cards == null) return rewards;
        for (int i = 0; i < cards.length; i++) {
            int remaining = cards[i];
            HabiCardKind kind = RewardGranter.FACTION_CARD_ORDER[i];
            while (remaining > 0) {
                int chunk = Math.min(remaining, MailComposeLimits.MAX_REWARD_AMOUNT);
                MailReward reward = HabiMailApi.factionCard(kind, chunk);
                if (reward == null) throw new IllegalStateException("身份卡附件构造失败");
                rewards.add(reward);
                remaining -= chunk;
            }
        }
        return rewards;
    }

    /** Legacy no-ID entry is deliberately fail-closed; callers must supply their persisted operation ID. */
    public static boolean sendMail(ServerPlayer target, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery) {
        NpcAiLog.LOGGER.error("Rejected mail send without stable operation ID");
        return false;
    }

    public static boolean sendMail(ServerPlayer target, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery,
                                   String mailId, int kcoins) {
        if (target == null) return false;
        return sendMail(target.getUUID(), target.getGameProfile().getName(),
            sender, title, content, expiresAt, cards, lottery, mailId, kcoins);
    }

    public static boolean sendMail(UUID targetUuid, String nameHint, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery,
                                   String mailId, int kcoins) {
        try {
            validateAttachments(cards);
            // Missing operation IDs are rejected, never replaced with a fresh retry ID.
            MailDeliveryStore.Payload payload = new MailDeliveryStore.Payload(mailId, targetUuid,
                nameHint == null ? "" : nameHint, sender, title, content, 0, expiresAt,
                cards == null ? new int[4] : cards, lottery, kcoins, "");
            MailDeliveryStore store = deliveryStore();
            store.prepare(payload);
            return retry(mailId, targetUuid);
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.error("Mail intent retained/rejected for operation {} recipient {}", mailId, targetUuid, failure);
            return false;
        }
    }

    public static void openMailbox(ServerPlayer player) {
        try {
            LotteryNetwork.sendOpenMailbox(player);
        } catch (Throwable e) {
            NpcAiLog.LOGGER.warn("MailBridge: failed to open mailbox for {}", player.getName().getString(), e);
        }
    }
}
