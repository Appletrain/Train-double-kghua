package com.kghua.npcai.service;

import com.habitrain.lottery.api.player.HabiAssetResult;
import com.habitrain.lottery.api.player.HabiCardApi;
import com.habitrain.lottery.api.player.HabiCardKind;
import com.habitrain.lottery.api.player.HabiFailure;
import com.kghua.npcai.NpcAiLog;
import net.minecraft.server.level.ServerPlayer;

/**
 * 「发身份卡」的唯一出口（3.0.0 / 09-29 新建）。
 *
 * 为什么单独成一个类：投稿奖励（{@code NpcAiMod}）与邮件奖励（{@code MailBridge}）两条链路
 * 发的是同一份东西，改上游 API 时要改的是**同一处**。之前这两份代码是各自直连 SRE 的
 * {@code ProgressionDataManager.addFactionCard}，换血后必须一起改——与其改两遍，不如收成一处。
 *
 * ★ 为什么用作者 API 而不是 SRE 直连：
 * {@link HabiCardApi} 内部**就是**建在 SRE 的 {@code ProgressionState} 之上（javap 可见它引用
 * {@code ProgressionState$FactionCardType}），但同时兼职 habitrain 自己的 {@code PlayerLotteryStore}
 * 与每日次数策略（{@code DailyFactionCardService} / {@code DailySelfSelectService}）。
 * 直连 SRE 会绕过后者：上游哪天把阵营卡整体挪进自己的存档，直连的写法就会静默变成
 * 「提示发了、玩家没收到」。走 API 则无论它搬到哪都在同一处生效。
 *
 * ★ 上限：作者 API 会按 {@code HabiCardApi.MAX_COUNT} 裁剪，超出部分发不出去。
 * 这是**有意接受**的：宁可少发也不把玩家的卡槽撑爆。被裁剪时打 warn 便于事后对账。
 *
 * 顺序约定：{@code cards[]} 恒为 杀手 / 平民 / 独赢中立 / 杀手中立
 * （与网站管理端表单、基座进度背包的展示顺序一致）。
 */
public final class RewardGranter {

    /** 4 种身份卡，下标即 {@code cards[]} 的位次 */
    public static final HabiCardKind[] FACTION_CARD_ORDER = {
        HabiCardKind.KILLER,
        HabiCardKind.CIVILIAN,
        HabiCardKind.NEUTRAL,
        HabiCardKind.NEUTRAL_FOR_KILLER
    };

    private RewardGranter() {}

    /**
     * 发身份卡。永不抛：单类失败只记日志，不影响其余三类与调用方主流程
     * （投稿结算/邮件投递都不该因为某一张卡发不出去而整条失败）。
     */
    public static void grantCards(ServerPlayer player, int[] cards) {
        if (player == null || cards == null) return;
        for (int i = 0; i < FACTION_CARD_ORDER.length && i < cards.length; i++) {
            if (cards[i] <= 0) continue;
            HabiCardKind kind = FACTION_CARD_ORDER[i];
            try {
                HabiAssetResult res = HabiCardApi.add(player, kind, cards[i]);
                if (res == null || !res.ok()) {
                    HabiFailure f = res == null ? HabiFailure.INTERNAL_ERROR : res.failure();
                    NpcAiLog.LOGGER.warn("[发卡] {} 的 {} +{} 未完全发放：{}",
                        player.getName().getString(), kind.id(), cards[i],
                        f == null ? "未知原因" : f.message());
                }
            } catch (Throwable t) {
                NpcAiLog.LOGGER.error("[发卡] {} 的 {} +{} 发放异常",
                    player.getName().getString(), kind.id(), cards[i], t);
            }
        }
    }

    /**
     * 旧「抽奖次数」的收尾：该资产在新抽奖系统里**已彻底不存在**（旧 {@code ItemSkinManager.addLootChance}
     * 不再指向任何抽奖入口）。这里不做任何发放，只记一条 info——
     * 形参仍在是因为网站管理端与投稿配置表单还带着这个字段，留着免得整条请求 400。
     * 等网站侧字段删干净（见需求 1B）之后，可以把这个方法连同形参一起删掉。
     */
    public static void noteLegacyLottery(ServerPlayer player, int lottery) {
        if (lottery > 0 && player != null) {
            noteLegacyLottery(player.getName().getString(), lottery);
        }
    }

    public static void noteLegacyLottery(String playerName, int lottery) {
        if (lottery > 0 && playerName != null && !playerName.isBlank()) {
            NpcAiLog.LOGGER.info("[发卡] {} 的旧「抽奖次数 +{}」已忽略（新抽奖系统无此资产）",
                playerName, lottery);
        }
    }
}
