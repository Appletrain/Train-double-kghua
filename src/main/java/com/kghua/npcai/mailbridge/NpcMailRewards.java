package com.kghua.npcai.mailbridge;

import com.kghua.npcai.NpcAiMod.CompensationSendResult;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.CompensationPending;
import com.kghua.npcai.data.CompensationSettings;
import com.kghua.npcai.data.CompensationSettingsStore;
import com.kghua.npcai.data.Contribution;
import com.kghua.npcai.data.ContributionRewardSettings;
import com.kghua.npcai.data.ContributionRewardStorage;
import com.kghua.npcai.data.ContributionStorage;
import com.kghua.npcai.data.MailRecord;
import com.kghua.npcai.data.MailStorage;
import com.kghua.npcai.server.DeathEventHandler;
import com.kghua.npcai.webbridge.OfflineUuid;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;

public final class NpcMailRewards {
    private NpcMailRewards() {}

    public static void onJoin(ServerPlayer player) {
        // 投递未过期且该玩家尚未收到的邮件（含投稿奖励邮箱）
        deliverPendingMailToPlayer(player);
        com.kghua.npcai.service.QuestionnaireService.retryPendingRewards();

        // 补发被小脑补偿（挂起队列上线重试，仅投递成功后移除）
        MinecraftServer server = player.getServer();
        for (CompensationPending cp : CompensationSettingsStore.getPending()) {
            if (cp.uuid.equals(player.getUUID())) {
                // Pre-upgrade pending entries have no stable attempt receipt. Do not attach cards
                // again when the old send may have succeeded before its local marker was saved.
                retainLegacyCompensation(cp);
            }
        }
        // 被脑榜每日清空兜底：跨天惰性重置（首次发生重置时顺带清空被脑榜计分板）
        if (CerebellumStorage.ensureBeDailyReset()) {
            DeathEventHandler.clearBeScoreboard(server);
        }
        // 自动补偿兜底：阈值中途改小、玩家上线时检查一次（幂等，今日已发不重复发）
        checkAutoCompensation(server, player.getUUID());
    }

    private static void deliverPendingMailToPlayer(ServerPlayer player) {
        UUID playerUuid = player.getUUID();
        String playerName = player.getName().getString();
        for (MailRecord record : MailStorage.loadAll()) {
            if (!record.isActive()) continue;
            if (!record.shouldSendTo(playerName)) continue;
            if (record.hasDeliveredPlayer(playerUuid, playerName)) continue;

            com.kghua.npcai.service.MailService.deliverRecord(record, playerUuid, playerName);
        }
    }

    /**
     * 发放被小脑补偿：优先通过 UUID 邮箱直接投递（支持在线与离线）；若邮箱未就绪则挂起待上线重试。
     */
    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount) {
        return new CompensationSendResult(false, false, "", "补偿请求必须提供稳定 operationId，请升级网站");
    }

    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount,
                                                           String operationId) {
        if (operationId == null || operationId.isBlank() || operationId.length() > 256)
            return new CompensationSendResult(false, false, "", "补偿请求缺少稳定 operationId");
        CompensationSettings s = CompensationSettingsStore.getSettings();
        if (targetUuid == null || beCount < 0)
            return new CompensationSendResult(false, false, "", "补偿收件人或次数无效");
        for (CompensationPending legacy : CompensationSettingsStore.getPending()) {
            if (targetUuid.equals(legacy.uuid)) {
                retainLegacyCompensation(legacy);
                return new CompensationSendResult(false, false, legacy.playerName,
                    "存在升级前未确认补偿，请先核对原投递，不能通过新操作ID重复发奖");
            }
        }
        try {
            var existing = MailBridge.deliveryStore().find("compensation:" + operationId, targetUuid);
            if (existing != null) {
                String expected = "由于您被小脑" + beCount + "次，特此补偿以下奖励。领取期限为永久。";
                if (!existing.payload().content().equals(expected))
                    return new CompensationSendResult(false, false, "", "补偿操作ID参数冲突，禁止换键绕过");
                boolean delivered = MailBridge.retry("compensation:" + operationId, targetUuid);
                return new CompensationSendResult(true, !delivered, existing.payload().gameId(),
                    delivered ? "原补偿投递已完成" : "原补偿投递保留待重试/核对");
            }
        } catch (java.io.IOException failure) {
            return new CompensationSendResult(false, false, "", "原补偿意图不可读，已拒绝新投递");
        }
        if (s.isEmpty()) {
            return new CompensationSendResult(false, false, "", "补偿内容未设置（身份卡/抽奖次数都为0），请先填写补偿内容");
        }
        ServerPlayer target = server.getPlayerList().getPlayer(targetUuid);
        String name = target != null
            ? target.getName().getString()
            : CerebellumStorage.getBeCerebellumedName(targetUuid);
        if (name == null || name.isBlank()) {
            name = targetUuid.toString().substring(0, 8);
        }
        String operation = "compensation:" + operationId;
        // Freeze parameters on the first accepted operation; later settings edits cannot change a retry.
        try {
            var store = MailBridge.deliveryStore();
            if (store.find(operation, targetUuid) == null) {
                MailBridge.validateAttachments(s.toCardsArray());
                store.prepare(new com.kghua.npcai.mailbridge.MailDeliveryStore.Payload(operation, targetUuid, name,
                    "系统", "被小脑补偿！", "由于您被小脑" + beCount + "次，特此补偿以下奖励。领取期限为永久。",
                    0, 0, s.toCardsArray(), s.getLottery(), 0, ""));
            }
            boolean delivered = MailBridge.retry(operation, targetUuid);
            return new CompensationSendResult(true, !delivered, name, delivered
                ? "补偿邮件已完成投递" : "补偿投递意图已持久保存，将自动重试（不确定任务需核对）");
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.error("Failed persisting compensation intent for {}", targetUuid, failure);
            return new CompensationSendResult(false, false, name, "补偿意图保存失败，未确认投递，请保留原操作核对/重试");
        }
    }

    /**
     * 自动补偿检查（09-01 改版）：被脑次数 ≥ 阈值且今天还没发过 → 发一次补偿邮件。
     * 一天只触发一次（deliveredDates 记录 uuid → 日期，跨天重置，与被脑榜每日清空联动）；
     * 被脑 4 次（阈值 2 时）不会额外再发第二次，第二天被脑榜清零重新计数后再达阈值又发。
     * 阈值 &lt;=0 关闭自动发放。被脑计数写入点（DeathEventHandler 两处 + JOIN 兜底）调用，幂等。
     */
    public static void checkAutoCompensation(MinecraftServer server, UUID uuid) {
        if (uuid == null || server == null) return;
        int threshold = CompensationSettingsStore.getSettings().getAutoThreshold();
        if (threshold <= 0) return;
        int count = CerebellumStorage.getBeCerebellumedCount(uuid);
        if (count < threshold) return;
        if (CompensationSettingsStore.isDeliveredToday(uuid)) return;
        String dailyOperation = "auto:" + java.time.LocalDate.now() + ":" + uuid;
        try {
            var existing = MailBridge.deliveryStore().find("compensation:" + dailyOperation, uuid);
            if (existing != null) {
                // The first threshold crossing fixes today's compensation; a later death count does
                // not mutate its parameters or invent a second reward operation.
                MailBridge.retry("compensation:" + dailyOperation, uuid);
                CompensationSettingsStore.markDelivered(uuid);
                return;
            }
        } catch (java.io.IOException failure) {
            LOGGER.error("Daily compensation intent unavailable; refusing replacement operation for {}", uuid, failure);
            return;
        }
        CompensationSendResult r = sendCompensation(server, uuid, count, dailyOperation);
        if (r.ok()) {
            CompensationSettingsStore.markDelivered(uuid);
            LOGGER.info("自动补偿：{} 被脑 {} 次（阈值 {}）已发补偿邮件（今日仅一次）",
                r.name(), count, threshold);
        }
    }

    private static void retainLegacyCompensation(CompensationPending pending) {
        try {
            String snapshot = pending.toJson().toString();
            String operation = "legacy-compensation:" + com.kghua.npcai.mailbridge.MailDeliveryStore.parametersDigest(snapshot);
            MailBridge.deliveryStore().reconcile(new com.kghua.npcai.mailbridge.MailDeliveryStore.Payload(operation,
                pending.uuid, pending.playerName, "系统", "被小脑补偿！", "旧补偿投递结果需要人工核对", 0, 0,
                pending.cards, pending.lottery, 0, ""), "Legacy compensation lacks durable mailbox receipt");
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.error("Retained unresolved legacy compensation for {}", pending.uuid, failure);
        }
    }

    /** 构建奖励摘要文本（全部为0返回空字符串） */
    public static String buildRewardSummary(int[] cards, int lottery) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4 && i < cards.length; i++) {
            if (cards[i] > 0) {
                sb.append(ContributionRewardSettings.CARD_LABELS[i]).append("×").append(cards[i]).append(" ");
            }
        }
        if (lottery > 0) {
            sb.append("抽奖次数×").append(lottery);
        }
        return sb.toString().trim();
    }

    /**
     * 发放投稿奖励。3.0.0（09-29）起转交 {@link com.kghua.npcai.service.RewardGranter}
     * ——与邮件奖励共用同一条发卡路径（走作者 API，不再直连 SRE 的 ProgressionDataManager）；
     * 「抽奖次数」在新抽奖系统里已不存在，只记日志不再发放。
     */
    public static void grantReward(ServerPlayer player, int[] cards, int lottery) {
        try {
            com.kghua.npcai.service.RewardGranter.grantCards(player, cards);
            com.kghua.npcai.service.RewardGranter.noteLegacyLottery(player, lottery);
        } catch (Exception e) {
            LOGGER.error("Failed to grant contribution reward to {}", player.getName().getString(), e);
        }
    }

    /**
     * 每期每分区（角色/修饰符）点赞前三名的固定 K币奖励（10-08 拍板 50/30/20）。
     * 10-26 修正：旧值误写 50_000/30_000/20_000（把「50K币」当成五万）——按用户口径
     * 「N K币 = 字面 N，K 不是千倍乘数」改为 50/30/20；已发错的第 6 期由运营单独更正。
     */
    private static final int[] CONTRIBUTION_PLACE_KCOINS = {50, 30, 20};

    /**
     * 自动结算所有已结束且未结算的投稿期（服务器启动时与每60秒检测调用）。
     * 每期时间一到自动结算：各分区（角色/修饰符）点赞前三名获得固定 K币奖励。
     */
    public static void autoSettleContributionPeriods(MinecraftServer server) {
        try {
            int current = Contribution.getCurrentPeriod();
            for (int p = 1; p < current; p++) {
                if (!ContributionRewardStorage.isSettled(p)) {
                    settleContributionPeriod(server, p);
                }
            }
        } catch (Exception e) {
            LOGGER.error("Auto-settle contribution periods failed", e);
        }
    }

    /**
     * 结算某期投稿奖励（自动触发，幂等）。
     * 10-08 免审改版：按分区（角色/修饰符）分别取点赞前三名（同赞取投稿更早者在前），
     * 固定发放 50/30/20 K币（绿苹果严格分离：只走邮件 K币通道）。
     * 奖励以永久有效邮箱发送；在线立即投递，离线由 deliverPendingMailToPlayer 上线自动投递。
     */
    private static void settleContributionPeriod(MinecraftServer server, int period) {
        if (period >= Contribution.getCurrentPeriod()) return;
        if (ContributionRewardStorage.isSettled(period)) return;
        boolean allPersisted = true;
        String[] placeNames = {"一", "二", "三"};
        int granted = 0;
        for (String type : Contribution.TYPES) {
            List<Contribution> list = new ArrayList<>();
            for (Contribution c : ContributionStorage.loadAll()) {
                // 仅已发布作品参与排名，且按分区分别排名（旧版遗留未发布的不参与）
                if (c.getPeriod() == period && c.isApproved() && type.equals(c.getType())) list.add(c);
            }
            list.sort(java.util.Comparator.comparingInt(Contribution::getLikes).reversed()
                .thenComparingLong(Contribution::getCreatedAt));
            for (int i = 0; i < CONTRIBUTION_PLACE_KCOINS.length && i < list.size(); i++) {
                Contribution c = list.get(i);
                int kcoins = CONTRIBUTION_PLACE_KCOINS[i];
                // 永久有效邮箱（endAt=0 无结束时间）：K币随邮件发放（投递时上行 mail.reward 幂等入账）
                boolean persisted = persistRewardMail(server, c.getAuthorId(), c.getAuthorName(), "投稿高点赞奖励！",
                    "恭喜您投稿的作品成为本期【" + type + "】分区点赞热度第" + placeNames[i] + "名，"
                        + kcoins + " K币奖励已随本邮件发放！", kcoins,
                    "contribution-period:" + period + ":" + type + ":" + c.getId());
                allPersisted &= persisted;
                ServerPlayer target = server.getPlayerList().getPlayer(c.getAuthorId());
                if (target != null && persisted) {
                    target.sendSystemMessage(Component.literal(
                        "§6恭喜！你在第" + period + "期投稿【" + type + "】分区中获第" + placeNames[i] + "名，"
                            + kcoins + " K币奖励邮件发布已保存，投递/网站确认由持久队列继续处理"));
                }
                granted++;
            }
        }
        if (allPersisted) ContributionRewardStorage.markSettled(period);
        else LOGGER.error("第{}期奖励意图未全部保存，将保留未结算并使用同操作ID重试", period);
        LOGGER.info("第{}期投稿奖励发布处理，共{}名；全部持久保存={}", period, granted, allPersisted);
    }

    /** Legacy no-ID overload is retained for binary/source compatibility but rejects delivery. */
    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content) {
        sendRewardMail(server, playerName, title, content, 0);
    }

    /**
     * 发送永久奖励邮件（endAt=0 = 无结束时间，长期有效）。
     * 白名单单人投递；在线玩家立即投递，离线玩家下次上线时由 deliverPendingMailToPlayer 自动投递。
     * kcoins>0 时随邮件发放 K币：投递时上行 mail.reward → 网站 grantMailKreward（mail_id+game_id 幂等）。
     */
    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content, int kcoins) {
        LOGGER.error("Rejected reward mail without stable operation ID; caller must retain its business operation");
    }

    public static boolean sendRewardMail(MinecraftServer server, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        return sendRewardMail(server, null, playerName, title, content, kcoins, operationId);
    }

    public static boolean sendRewardMail(MinecraftServer server, UUID authorUuid, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        if (operationId == null || operationId.isBlank() || operationId.length() > 256) return false;
        return persistRewardMail(server, authorUuid, playerName, title, content, kcoins, "reward:" + operationId);
    }

    private static boolean persistRewardMail(MinecraftServer server, UUID explicitUuid, String playerName, String title,
                                              String content, int kcoins, String operation) {
        try {
            long now = System.currentTimeMillis();
            if (kcoins < 0 || kcoins > 100000) throw new IllegalArgumentException("Invalid reward coin amount");
            UUID id = UUID.nameUUIDFromBytes(operation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String digest = com.kghua.npcai.mailbridge.MailDeliveryStore.parametersDigest(
                operation.length() + ":" + operation + ":" + playerName.length() + ":" + playerName
                    + ":" + title.length() + ":" + title + ":" + content + ":" + kcoins);
            MailRecord record = MailStorage.get(id);
            if (record == null) {
                record = new MailRecord(id);
                record.setTitle(title);
                record.setContent(content);
                record.setSendMode(1);
                record.setPlayerNames(java.util.Collections.singletonList(playerName));
                record.setStartAt(now);
                record.setEndAt(0);
                record.setSentAt(now);
                record.setKcoins(kcoins);
            }
            if (!MailStorage.savePublication(record, "系统", digest)) return false;
            ServerPlayer online = server == null ? null
                : (explicitUuid != null ? server.getPlayerList().getPlayer(explicitUuid)
                    : server.getPlayerList().getPlayerByName(playerName));
            UUID targetUuid = explicitUuid != null ? explicitUuid
                : (online != null ? online.getUUID() : OfflineUuid.of(playerName));
            String canonicalName = online != null ? online.getName().getString() : playerName;
            com.kghua.npcai.service.MailService.deliverRecord(record, targetUuid, canonicalName);
            return true; // Publication, not website credit, is durable; retryPublished owns deferred recipients.
        } catch (Exception failure) {
            LOGGER.error("Failed to persist reward mail operation {}", operation, failure);
            return false;
        }
    }
}
