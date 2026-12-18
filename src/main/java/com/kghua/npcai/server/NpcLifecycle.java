package com.kghua.npcai.server;

import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.ContributionRewardStorage;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.data.NpcDataManager;
import com.kghua.npcai.data.PlayerMapGroupStorage;
import com.kghua.npcai.data.PlayerNameIndex;
import com.kghua.npcai.data.TeleportPointStorage;
import com.kghua.npcai.data.TitleStorage;
import com.kghua.npcai.mailbridge.NpcMailRequests;
import com.kghua.npcai.mailbridge.NpcMailRewards;
import com.kghua.npcai.network.SyncAiConfigPacket;
import com.kghua.npcai.network.SyncCerebellumSettingsPacket;
import com.kghua.npcai.network.SyncContributionRewardsPacket;
import com.kghua.npcai.network.SyncMailBindingPacket;
import com.kghua.npcai.player.PlayerPendingTracker;
import com.kghua.npcai.server.config.ConfigFileManager;
import com.kghua.npcai.server.config.NpcAiServerConfig;
import com.kghua.npcai.service.PendingTradeQueue;
import com.kghua.npcai.webbridge.NpcWebRequests;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;

public final class NpcLifecycle {
    private NpcLifecycle() {}

    private NpcReminders reminders = new NpcReminders();

    public static void register() {
        new NpcLifecycle().install();
    }

    private void install() {
        // 玩家进入服务器时，将服务端默认 AI API URL 同步给客户端
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            // 3.2.4（W3）：记入名字→实际 UUID 索引（网站 game_id 大小写不一致时的解析依据）
            PlayerNameIndex.remember(handler.getPlayer());
            String defaultUrl = NpcAiServerConfig.getDefaultAiApiUrl();
            sender.sendPacket(new SyncAiConfigPacket(defaultUrl,
                PlayerMapGroupStorage.isMember(handler.getPlayer().getUUID()),
                NpcAdminStorage.isAdmin(handler.getPlayer().getUUID()),
                handler.getPlayer().hasPermissions(2)));
            // 同步小脑设置与排行榜数据（小脑榜方块依赖）
            sender.sendPacket(new SyncCerebellumSettingsPacket(
                CerebellumStorage.getSettings(), CerebellumService.buildCerebellumLeaderboard(server), CerebellumService.buildBeCerebellumed(server)));

            // 同步问卷绑定邮箱状态（管理端按钮显示当前绑定问卷）
            MailBindingStorage.Binding mb = null;
            try {
                mb = MailBindingStorage.get();
            } catch (RuntimeException failure) {
                LOGGER.error("Mail binding unavailable; joining player receives no binding authorization", failure);
            }
            sender.sendPacket(new SyncMailBindingPacket(mb == null ? "" : mb.questionnaireId,
                mb == null ? "" : NpcMailRequests.bindingTitle(mb.questionnaireId)));

            // 同步投稿奖励设置（管理端投稿奖励分区显示）
            sender.sendPacket(new SyncContributionRewardsPacket(ContributionRewardStorage.getSettings()));

            NpcMailRewards.onJoin(handler.getPlayer());
            // 执行离线排队交易（网站发起的 buy 在买家离线时入队，上线后走在线路径完成）
            PendingTradeQueue.flushPlayer(handler.getPlayer(), server);

            // 补发离线期间获得的投稿奖励（每期前三名：身份卡/抽奖次数需在线发放，邮箱已随上线投递）
            ServerPlayer joining = handler.getPlayer();
            ContributionRewardStorage.PendingReward pending = ContributionRewardStorage.takePending(joining.getUUID());
            if (pending != null) {
                NpcMailRewards.grantReward(joining, pending.cards, pending.lottery);
                joining.sendSystemMessage(Component.literal("§6投稿奖励已发送至邮箱，请查收！"));
            }

            // 上线即应用称号（有称号的立即入队；无称号不触碰任何队伍）
            TitleManager.ensurePlayerTitle(joining);
        });

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            com.kghua.npcai.data.NpcAiPaths.bindServer(server);
            PlayerPendingTracker.load();
            PlayerMapGroupStorage.load();
            NpcAdminStorage.load();
            MailBindingStorage.load();
            ContributionRewardStorage.load();
            TitleStorage.load();
            // 清理称号系统自己名下的空队伍（离线改名残留/崩溃残留；绝不动其他队伍）
            TitleManager.cleanupOrphanTeams(server);
            // 预加载服务端配置并执行自动迁移（模板补缺写回；早于 SERVER_STARTED 的 WebBridge.start 与玩家 JOIN）
            ConfigFileManager.migrateIfNeeded();
            // 预加载 NPC 单例数据，避免区块加载时触发磁盘扫描
            NpcDataManager.loadAll();
            // 全局传送点（所有 NPC 共享；首次加载自动从历史 NPC 数据迁移）
            TeleportPointStorage.load();
        });

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            CerebellumService.ensureCerebellumObjectives(server);
            NpcMailRewards.autoSettleContributionPeriods(server);
            NpcWebRequests.start(server);
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            // 每 tick：有称号的玩家确保队伍存在/前缀正确/颜色正确/已入队（游戏会吞队伍，每秒兜底不够）
            TitleManager.ensureAllTitles(server);
            if (server.getTickCount() % 20 == 0) {
                reminders.tick(server);
            }
            if (server.getTickCount() % 6000 == 0) { // 每 5 分钟保存一次
                NpcDataManager.saveAll();
                PlayerMapGroupStorage.save();
                TitleStorage.save();
            }
            // 每2秒检测小脑计分板变化并广播（管理员 /scoreboard 指令修改实时同步到管理端与小脑榜方块）
            if (server.getTickCount() % 40 == 0) {
                CerebellumService.broadcastCerebellumIfChanged(server);
            }
            if (server.getTickCount() % 200 == 0) {
                com.kghua.npcai.service.MailService.retryPublished(server);
                com.kghua.npcai.service.QuestionnaireService.retryPendingRewards();
            }
            // 每60秒检测：投稿期数到期自动结算（每期时间一到自动结算前三名奖励）
            if (server.getTickCount() % 1200 == 0) {
                NpcMailRewards.autoSettleContributionPeriods(server);
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            NpcWebRequests.stop();
            NpcDataManager.saveAll();
            PlayerPendingTracker.save();
            PlayerMapGroupStorage.save();
            TitleStorage.save();
            com.kghua.npcai.data.AtomicFiles.flushAsync();
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            NpcAiPaths.unbindServer();
            reminders = new NpcReminders();
            CerebellumService.reset();
        });
    }
}
