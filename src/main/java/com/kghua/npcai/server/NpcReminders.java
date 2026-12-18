package com.kghua.npcai.server;

import com.kghua.npcai.data.ContributionStorage;
import com.kghua.npcai.mailbridge.MailBridge;
import com.kghua.npcai.player.PlayerPendingTracker;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class NpcReminders {

    private int lastReminderMinute = -1;
    private int lastLikeReminderMinute = -1;

    void tick(MinecraftServer server) {
            // 每10分钟整分时刻（分钟%10==0）提醒有未完成事项的玩家
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            if (now.getMinute() % 10 == 0 && now.getSecond() < 2 && lastReminderMinute != now.getMinute()) {
                lastReminderMinute = now.getMinute();
                sendPendingReminders(server);
            }
            // 投稿点赞提醒：单独 20 分钟一次（不并入上面 10 分钟的提醒）
            if (now.getMinute() % 20 == 0 && now.getSecond() < 2 && lastLikeReminderMinute != now.getMinute()) {
                lastLikeReminderMinute = now.getMinute();
                sendLikeReminders(server);
            }
    }

    /** 投稿点赞提醒（每 20 分钟）：今日点赞没点完且当期还有作品可点（红点规则同源） */
    private void sendLikeReminders(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!PlayerPendingTracker.hasLikePending(player)) continue;
            int remaining = ContributionStorage.getRemainingLikes(player.getUUID());
            player.sendSystemMessage(Component.literal(
                "§e[提醒] 您今日还有 " + remaining + " 次投稿点赞未点！"));
        }
    }

    private void sendPendingReminders(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            int mailCount = 0;
            try {
                mailCount = MailBridge.getUnreadCount(player);
            } catch (Exception ignored) {
            }
            int questionnaireCount = 0;
            try {
                String playerName = player.getName().getString();
                UUID playerUuid = player.getUUID();
                for (com.kghua.npcai.data.Questionnaire q : com.kghua.npcai.data.QuestionnaireStorage.loadAll()) {
                    if (q.isActive() && !q.hasResponded(playerUuid, playerName)) {
                        questionnaireCount++;
                    }
                }
            } catch (Exception ignored) {
            }
            if (mailCount > 0) {
                player.sendSystemMessage(Component.literal("§e[提醒] 您有" + mailCount + "封未读邮件！"));
            }
            if (questionnaireCount > 0) {
                player.sendSystemMessage(Component.literal("§e[提醒] 您有" + questionnaireCount + "个未填问卷！"));
            }
        }
    }
}
