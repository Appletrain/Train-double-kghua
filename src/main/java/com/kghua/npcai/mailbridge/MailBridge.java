package com.kghua.npcai.mailbridge;

import com.habitrain.lottery.mail.LocalMailboxStore;
import com.habitrain.lottery.mail.LocalMailboxStore.MailJson;
import com.habitrain.lottery.mail.MailDraft;
import com.habitrain.lottery.mail.MailService;
import com.habitrain.lottery.network.LotteryNetwork;
import com.habitrain.lottery.storage.WorldLotteryPaths;
import com.kghua.npcai.NpcAiMod;
import io.wifi.starrailexpress.progression.ProgressionDataManager;
import io.wifi.starrailexpress.progression.ProgressionState;
import io.wifi.starrailexpress.util.ItemSkinManager;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 邮件桥接层：将 npcai 的邮件业务接入第三方模组 habitrain_lottery 的邮箱系统
 * （邮箱方块 habitrain_lottery:mailbox，数据存 &lt;世界&gt;/habitrain_lottery/mail/players/&lt;uuid&gt;.json）。
 *
 * 注意：
 * - 未读数用 LocalMailboxStore.load 统计（无副作用），绝不能用 MailService.list ——
 *   它会把未读邮件置为已读并落盘，破坏未读状态。
 * - habitrain 的领取（MailService.claim）只解析 hltmail:v1: 结构化奖励
 *   （DRAWS/COINS/FACTION_CARD），不执行任意命令 → 我方奖励（身份卡）
 *   改为在投递时立即发放给收件人，邮件作为通知凭证。
 * - 2026-08-16：抽奖系统已断开（官方皮肤系统不开放，自建前不接），
 *   抽奖次数奖励不再发放（lottery 参数保留仅为兼容调用方，忽略）。
 * - 全部投递发生在玩家在线时（管理员投递在线目标 + JOIN 时补发），无需 sendOffline。
 */
public class MailBridge {

    private MailBridge() {}

    /** 4种身份卡类型（顺序与基座mod进度背包展示一致：杀手/平民/独赢中立/杀手中立） */
    private static final ProgressionState.FactionCardType[] REWARD_CARD_TYPES = {
        ProgressionState.FactionCardType.KILLER,
        ProgressionState.FactionCardType.CIVILIAN,
        ProgressionState.FactionCardType.NEUTRAL,
        ProgressionState.FactionCardType.NEUTRAL_FOR_KILLER
    };

    /** 未读数缓存（uuid → [count, checkedAt, failUntil]）：
     *  NPC 红点/待办检查会高频调用本方法（曾每 tick 读磁盘 JSON 刷屏），缓存 2 秒降频；
     *  异常时 failUntil=Long.MAX_VALUE → 本会话内该玩家永久返回 0，不再逐次打日志刷屏。
     *  恢复途径：服务器重启，或 sendMail 成功时 invalidateUnread 清缓存后自动重试。
     *  注意：!WorldLotteryPaths.ready() 属启动期正常状态（try 内 return 0），不触发失败降级。 */
    private static final Map<UUID, long[]> UNREAD_CACHE = new ConcurrentHashMap<>();
    private static final long UNREAD_CACHE_MS = 2000L;

    /** 未读邮件数（未过期 && 未领取 && 未读）。habitrain 未初始化或异常时安全返回 0。 */
    public static int getUnreadCount(ServerPlayer player) {
        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        long[] cached = UNREAD_CACHE.get(uuid);
        if (cached != null) {
            if (now < cached[2]) return 0; // 失败冷却期内直接返回 0，不再尝试
            if (now - cached[1] < UNREAD_CACHE_MS) return (int) cached[0];
        }
        int count = 0;
        try {
            if (!WorldLotteryPaths.ready()) return 0;
            for (MailJson m : LocalMailboxStore.load(uuid)) {
                if (m.claimed) continue;
                if (m.read) continue;
                if (m.expiresAt > 0 && now > m.expiresAt) continue;
                count++;
            }
            UNREAD_CACHE.put(uuid, new long[]{count, now, 0L});
        } catch (Throwable e) {
            // 永久降级（本会话）：不再每调用打 warn+完整堆栈刷屏（曾每 5s 冷却到期即重试）；
            // 重启或 sendMail 成功后 invalidateUnread 清缓存自动恢复
            UNREAD_CACHE.put(uuid, new long[]{0L, now, Long.MAX_VALUE});
            NpcAiMod.LOGGER.debug("MailBridge: failed to count unread mails for {}, unread check disabled for this session",
                player.getName().getString(), e);
            return 0;
        }
        return count;
    }

    /** 投递成功后清未读缓存，红点立即生效。 */
    public static void invalidateUnread(UUID uuid) {
        UNREAD_CACHE.remove(uuid);
    }

    /**
     * 投递邮件到 habitrain 邮箱：先立即发放奖励（4种身份卡各 cards[i] 张），
     * 再通过 MailService.send 投递（邮件作为通知凭证）。返回是否投递成功。
     * lottery 参数保留仅为兼容调用方，抽奖系统已断开，忽略。
     */
    public static boolean sendMail(ServerPlayer target, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery) {
        try {
            if (!WorldLotteryPaths.ready()) return false;
            grantReward(target, cards, lottery);
            MailDraft draft = new MailDraft(sender, title, content, expiresAt, Collections.emptyList());
            boolean ok = MailService.send(target, draft);
            if (ok) invalidateUnread(target.getUUID());
            return ok;
        } catch (Throwable e) {
            NpcAiMod.LOGGER.error("MailBridge: failed to send mail '{}' to {}", title, target.getName().getString(), e);
            return false;
        }
    }

    /** 发放奖励：身份卡（基座mod进度背包）+抽奖次数（与投稿奖励 grantReward 一致） */
    private static void grantReward(ServerPlayer player, int[] cards, int lottery) {
        for (int i = 0; i < 4 && cards != null && i < cards.length; i++) {
            if (cards[i] > 0) {
                ProgressionDataManager.addFactionCard(player, REWARD_CARD_TYPES[i], cards[i]);
            }
        }
        if (lottery > 0) {
            ItemSkinManager.addLootChance(player, lottery);
        }
    }

    /** 打开 habitrain_lottery 的邮箱界面（与邮箱方块右键同界面）。 */
    public static void openMailbox(ServerPlayer player) {
        try {
            LotteryNetwork.sendOpenMailbox(player);
        } catch (Throwable e) {
            NpcAiMod.LOGGER.warn("MailBridge: failed to open mailbox for {}", player.getName().getString(), e);
        }
    }
}
