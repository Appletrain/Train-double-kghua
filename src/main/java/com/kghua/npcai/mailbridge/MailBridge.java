package com.kghua.npcai.mailbridge;

import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiMailApi;
import com.habitrain.lottery.mail.LocalMailboxStore;
import com.habitrain.lottery.mail.LocalMailboxStore.MailJson;
import com.habitrain.lottery.network.LotteryNetwork;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.WebBridge;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 邮件桥接层：将 npcai 的邮件业务接入第三方模组 habitrain_lottery 的邮箱系统
 * （邮箱方块 habitrain_lottery:mailbox，数据存 &lt;世界&gt;/habitrain_lottery/mail/players/&lt;uuid&gt;.json）。
 *
 * 2.6.1（09-17）：投递改走作者官方 API（HabiMailApi.send + draft），不再自己 new MailDraft / 直连
 * habitrain 的 MailService 与 WorldLotteryPaths。仍然直连的两处是作者文档 §12「有意不暴露」的：
 * 邮件**读取**（未读数用 LocalMailboxStore.load 统计，走不了 API）与**打开邮箱界面**
 * （LotteryNetwork.sendOpenMailbox）。领取也仍由玩家在游戏内点（我们不代领）。
 *
 * 注意：
 * - 未读数用 LocalMailboxStore.load 统计（无副作用），绝不能用 MailService.list ——
 *   它会把未读邮件置为已读并落盘，破坏未读状态。
 * - habitrain 的领取（MailService.claim）只解析邮件自带的结构化奖励
 *   （{@code MailReward}：绿苹果/阵营卡/自选卡/皮肤/突破上限卡/箱子/钥匙），不执行任意命令
 *   → 我方奖励（身份卡 + K币）改为在**投递时立即发放**给收件人，邮件只作通知凭证
 *   （所以 draft 的 rewards 传空：内容在正文里，附件再挂一遍就会发两遍）。
 * - 2026-08-16 起「抽奖次数」奖励已不再发放；09-29 上游换血后该资产彻底不存在，
 *   lottery 形参仅为兼容网站管理端的既有字段而保留（见 grantReward）。
 * - 全部投递发生在玩家在线时（管理员投递在线目标 + JOIN 时补发），无需 sendOffline。
 */
public class MailBridge {

    private MailBridge() {}

    /** 未读数缓存（uuid → [count, checkedAt, failUntil]）：
     *  NPC 红点/待办检查会高频调用本方法（曾每 tick 读磁盘 JSON 刷屏），缓存 2 秒降频；
     *  异常时 failUntil=Long.MAX_VALUE → 本会话内该玩家永久返回 0，不再逐次打日志刷屏。
     *  恢复途径：服务器重启，或 sendMail 成功时 invalidateUnread 清缓存后自动重试。
     *  注意：!HabiLotteryApi.isReady() 属启动期正常状态（try 内 return 0），不触发失败降级。 */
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
            if (!HabiLotteryApi.isReady()) return 0;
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
     * 无 K币附件路径（兼容旧调用，委托 8 参版本：mailId=null、kcoins=0 不上报）。
     */
    public static boolean sendMail(ServerPlayer target, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery) {
        return sendMail(target, sender, title, content, expiresAt, cards, lottery, null, 0);
    }

    /**
     * 投递邮件（8 参版，09-09 邮箱K币）：同 6 参版，另携带发布记录 UUID（mailId）与 K币附件数
     * （kcoins，来自 MailRecord）。投递成功后 K币附件立即上报网站账本——上行
     * {"type":"event","event":{"type":"mail.reward","data":{gameId,mailId,coins}}}，
     * 网站按 (mail_id,game_id) 幂等入账；断线时信封进缓冲，重连 hello_ok 后补发
     * （见下方静态钩子，mailId 幂等，重复收无害）。mailId 为空或 kcoins<=0 → 不上报。
     */
    public static boolean sendMail(ServerPlayer target, String sender, String title,
                                   String content, long expiresAt, int[] cards, int lottery,
                                   String mailId, int kcoins) {
        try {
            if (!HabiLotteryApi.isReady()) return false;
            grantReward(target, cards, lottery);
            // 附件走邮件正文展示，奖励已在上方 grantReward 立即发放（邮件只作通知凭证），故 rewards 传空
            boolean ok = HabiMailApi.send(target,
                HabiMailApi.draft(sender, title, content, expiresAt, List.of()));
            if (ok) {
                invalidateUnread(target.getUUID());
                if (kcoins > 0 && mailId != null && !mailId.isEmpty()) {
                    reportKcoinReward(target.getName().getString(), mailId, kcoins);
                }
            }
            return ok;
        } catch (Throwable e) {
            NpcAiMod.LOGGER.error("MailBridge: failed to send mail '{}' to {}", title, target.getName().getString(), e);
            return false;
        }
    }

    // ---- 邮箱K币上行（09-09） ----

    /** 待补发的 mail.reward 信封（网站断线期间投递成功 → 缓冲；重连后统一补发，mailId 幂等无害） */
    private static final CopyOnWriteArrayList<JsonObject> PENDING_KCOIN_REWARDS = new CopyOnWriteArrayList<>();
    private static final int PENDING_MAX = 512;

    static {
        // 断线补发钩子：与 KRewardReporter 的 game.end 并存（WebBridge 持多钩子，addOnReady 追加不覆盖）
        WebBridge.addOnReady(() -> {
            for (JsonObject p : PENDING_KCOIN_REWARDS) {
                if (WebBridge.sendReliable(p)) PENDING_KCOIN_REWARDS.remove(p);
            }
            if (!PENDING_KCOIN_REWARDS.isEmpty()) {
                NpcAiMod.LOGGER.warn("[邮箱K币] 仍有 {} 条 mail.reward 未送达（网站未连接，继续缓冲）", PENDING_KCOIN_REWARDS.size());
            }
        });
    }

    /** 上行 mail.reward（K币附件到账上报）；未连接 → 缓冲等重连补发 */
    private static void reportKcoinReward(String gameId, String mailId, int coins) {
        JsonObject ev = new JsonObject();
        ev.addProperty("type", "event");
        JsonObject body = new JsonObject();
        body.addProperty("type", "mail.reward");
        JsonObject data = new JsonObject();
        data.addProperty("gameId", gameId);
        data.addProperty("mailId", mailId);
        data.addProperty("coins", coins);
        body.add("data", data);
        ev.add("event", body);
        if (!WebBridge.sendReliable(ev)) {
            if (PENDING_KCOIN_REWARDS.size() < PENDING_MAX) {
                PENDING_KCOIN_REWARDS.add(ev);
                NpcAiMod.LOGGER.warn("[邮箱K币] 网站未连接，{} 的 K币 +{}（mailId {}）缓冲待重连补发", gameId, coins, mailId);
            } else {
                NpcAiMod.LOGGER.error("[邮箱K币] {} 的 K币 +{}（mailId {}）补发缓冲已满被丢弃，需线下补发", gameId, coins, mailId);
            }
            return;
        }
        NpcAiMod.LOGGER.info("[邮箱K币] {} 邮件投递成功，K币 +{} 已上报（mailId {}）", gameId, coins, mailId);
    }

    /**
     * 发放奖励：身份卡（4 类阵营卡）。
     *
     * 3.0.0（09-29）起转交 {@link com.kghua.npcai.service.RewardGranter}——与投稿奖励共用
     * 同一条发卡路径（走作者 API 而不是 SRE 的 {@code ProgressionDataManager}，理由见该类注释）。
     * 「抽奖次数」在新抽奖系统里已不存在，只记日志不再发放（形参保留见下）。
     */
    private static void grantReward(ServerPlayer player, int[] cards, int lottery) {
        com.kghua.npcai.service.RewardGranter.grantCards(player, cards);
        com.kghua.npcai.service.RewardGranter.noteLegacyLottery(player, lottery);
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
