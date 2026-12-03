package com.kghua.npcai.service;

import com.kghua.npcai.NpcAiMod;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 死亡推送（09-17）：玩家死亡变旁观时，单独给他推 4 行网站宣传，末行可点击跳转列车小网站。
 *
 * <p>触发口径：**任何死亡都推**（掉车 / 中毒 / 自爆 / 被击杀…，不区分模式、不区分死因），
 * **每局每人一次**——复用 DeathEventHandler 那套「按局去重的守卫集合」范式，
 * 局末结算与开局初始化时由它调用 {@link #clearRound()} 清空。
 *
 * <p>安全：跳转 URL 只来自本类常量，绝不接受任何外部/调用方传入（与 RestNotifyService
 * 同一套防钓鱼写法）。点击后由原版客户端弹「是否打开链接」确认框。
 *
 * <p>健壮性：自己吞掉全部异常并记日志——宣传推送绝不能影响死亡处理主流程。
 */
public final class DeathPushService {

    /** 网站首页（第 4 行的跳转目标）：常量拼装，不接受外部输入 */
    private static final String SITE_URL = "https://www.kgpaly.cloud/train";

    /** 正文三行（逐字，勿改） */
    private static final String[] LINES = {
        "带带啦？那就来列车小网站看看吧！",
        "这里有新上新的商城物品，可以购买角色卡等道具，看看自己的游戏数据复盘一下，等下一把杀光他们！",
        "还可以来休息区打两把斗地主等待游戏结束，还有很多好玩的小游戏，快来看看吧！",
    };

    /** 第 4 行：可点击跳转（逐字，勿改） */
    private static final String LINK_LINE = "点我前往列车小网站！";

    /** 本局已推送过的玩家（每局每人一次） */
    private static final Set<UUID> PUSHED_THIS_GAME = ConcurrentHashMap.newKeySet();

    private DeathPushService() {}

    /** 一局结束 / 开局初始化时清空（由 DeathEventHandler 与其它局内守卫同步调用） */
    public static void clearRound() {
        PUSHED_THIS_GAME.clear();
    }

    /** 玩家死亡 → 单独推 4 行（本局已推过则跳过） */
    public static void pushOnDeath(ServerPlayer player) {
        try {
            if (player == null) return;
            if (!PUSHED_THIS_GAME.add(player.getUUID())) return; // 每局每人一次

            for (String line : LINES) {
                player.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GOLD));
            }
            MutableComponent link = Component.literal(LINK_LINE)
                .withStyle(ChatFormatting.AQUA)
                .withStyle(ChatFormatting.UNDERLINE)
                .withStyle(style -> style.withClickEvent(
                    new ClickEvent(ClickEvent.Action.OPEN_URL, SITE_URL)));
            player.sendSystemMessage(link);
        } catch (Throwable t) {
            NpcAiMod.LOGGER.warn("死亡推送发送失败（{}）", player == null ? "?" : player.getName().getString(), t);
        }
    }
}
