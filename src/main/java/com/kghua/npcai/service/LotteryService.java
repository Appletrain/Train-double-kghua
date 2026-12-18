package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiCardApi;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.OfflineUuid;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 抽奖终端的总览（网站 lottery.state）：网站抽奖页顶部那条余额栏 + 各页签的可用性开关。
 *
 * <h2>3.0.0（09-29）为什么只剩这么点</h2>
 * 2.x 的这个类是「网页版抽卡」——自己复刻 {@code LotteryManager} 的概率分组、自己算金币折算、
 * 自己写抽奖历史。上游 1.1.43 把那一整套（{@code LotteryManager} / {@code CoinToDrawService} /
 * {@code LotteryConfigService} / {@code LotteryHistoryStore}）**整块删掉了**：金币与抽数不再是资产，
 * 绿苹果是唯一货币，皮肤只能靠**箱子 + 钥匙**开出（见 {@link CrateFacade}）。
 *
 * 于是这里不再持有任何玩法逻辑，只做三件事：
 * 1. 绿苹果余额（离线可读，读世界落盘）；
 * 2. 未读邮件红点；
 * 3. 告诉网站**这台服务器支持哪些页签**——1.1.43 没有商店（{@code DailyShopService} 是 1.1.48 才有），
 *    箱子未配置时开箱页也是空的。网站据此灰页签而不是报错。
 *
 * ★ 网站侧协议的「发放入口」清单（用户拍板「绿苹果不发放、严格分离」）：
 * 本类与 {@link HabiAssets} 一样**没有任何绿苹果写方法**。绿苹果只能来自
 * 每日任务领取（{@link DailyTaskService#claim}）、邮件附件（玩家在游戏内领取）、开箱与商店找零，
 * 四条全在上游自己手里。
 */
public final class LotteryService {

    private LotteryService() {}

    /**
     * 总览：`{greenApples, online, unreadMail, dailyFactionRemaining, dailySelfSelectRemaining,
     * serverSupport:{crate,tasks,warehouse,shop,shopReason}, cratesConfigured}`
     *
     * `cratesConfigured` 单独给出来是因为「有箱子目录但全是停用/归档的」和「一个箱子都没有」
     * 在网站上是两句不同的文案（前者「运营未启用」，后者「服务器未配置箱子」）。
     */
    public static JsonObject state(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        UUID uuid = uuidOf(gameId);

        boolean ready;
        try {
            ready = HabiLotteryApi.isReady();
        } catch (Throwable t) {
            ready = false;
        }

        r.addProperty("greenApples", ready ? HabiAssets.greenApples(uuid) : 0);
        ServerPlayer online = server.getPlayerList().getPlayerByName(gameId);
        r.addProperty("online", online != null);
        r.addProperty("unreadMail", online != null ? mailUnread(online) : offlineUnread(uuid));

        // 今日次数（阵营卡 / 自选卡）：网站顶部栏直接显示，免得玩家为了看次数进游戏
        int faction = 0;
        int selfSelect = 0;
        if (ready) {
            try {
                faction = HabiCardApi.dailyFactionCardRemaining(uuid);
                selfSelect = HabiCardApi.dailySelfSelectRemaining(uuid);
            } catch (Throwable t) {
                // 未就绪/存档损坏：按 0 显示，不把整页请求打死
            }
        }
        r.addProperty("dailyFactionRemaining", faction);
        r.addProperty("dailySelfSelectRemaining", selfSelect);

        int crateCount = crateEntryCount();
        JsonObject support = new JsonObject();
        support.addProperty("crate", crateCount > 0);
        support.addProperty("tasks", true);
        support.addProperty("warehouse", true);
        support.addProperty("shop", GreenAppleShopBridge.supported());
        support.addProperty("shopReason", GreenAppleShopBridge.reason());
        r.add("serverSupport", support);
        r.addProperty("cratesConfigured", crateCount);
        return r;
    }

    // ---------- 工具 ----------

    /** UUID：在线用玩家自己的，离线走与游戏内一致的离线 UUID 推导（世界落盘就是按它存的） */
    private static UUID uuidOf(String gameId) {
        return OfflineUuid.of(gameId);
    }

    /** 未读邮件：在线走 MailBridge 的 2s 缓存（与游戏内红点同源） */
    private static int mailUnread(ServerPlayer player) {
        try {
            return com.kghua.npcai.mailbridge.MailBridge.getUnreadCount(player);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 未读邮件：离线自己数（不能走 MailService.list，它会把未读置成已读） */
    private static int offlineUnread(UUID uuid) {
        try {
            if (!HabiLotteryApi.isReady()) return 0;
            long now = System.currentTimeMillis();
            int count = 0;
            for (var m : LotteryOperations.current().inbox(uuid)) {
                if (m.claimed() || m.read()) continue;
                if (m.expiresAt() > 0 && now > m.expiresAt()) continue;
                count++;
            }
            return count;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 目录里未归档的箱子数（0 = 运营还没配箱子，网站显示「暂无箱子」而不是「加载失败」） */
    private static int crateEntryCount() {
        try {
            var entries = LotteryOperations.current().crates();
            if (entries == null) return 0;
            int n = 0;
            for (LotteryOperations.Crate e : entries) {
                if (e != null && !e.archived()) n++;
            }
            return n;
        } catch (Throwable t) {
            NpcAiLog.LOGGER.debug("[抽奖] 读取箱子目录失败: {}", t.toString());
            return 0;
        }
    }
}
