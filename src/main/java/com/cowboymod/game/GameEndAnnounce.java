package com.cowboymod.game;

import com.kghua.npcai.NpcAiLog;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 局末聊天框广播（09-14 需求）：每局列车游戏结束时，给全员聊天框发一条可点击消息
 * 「点击前往列车小网站！」，点击后用浏览器打开 https://www.kgpaly.cloud/train。
 *
 * 独立注册 OnGameEnd（不能塞进 DeathEventHandler：那里含小脑模式白名单，非观察局不走）；
 * 与 KRewardReporter 各注册各的，互不影响。announce 整体 try/catch —— 广播失败绝不影响
 * 结算/上报流程。
 */
public final class GameEndAnnounce {

    /** 列车小网站地址（与网站方块右键确认屏同一地址，NpcAiClient 内联常量） */
    private static final String SITE_URL = "https://www.kgpaly.cloud/train";
    private static final String TEXT = "点击前往列车小网站！";

    private GameEndAnnounce() {}

    public static void register() {
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, gameWorldComp) -> announce(world));
    }

    private static void announce(ServerLevel world) {
        try {
            if (world == null) return;
            MinecraftServer server = world.getServer();
            if (server == null) return;
            // 金色下划线 + 点击打开浏览器（照 RestNotifyService 的 broadcast 范式）；
            // broadcastSystemMessage(msg, false) = 全员可见的系统消息
            MutableComponent msg = Component.literal(TEXT)
                .withStyle(ChatFormatting.GOLD)
                .withStyle(ChatFormatting.UNDERLINE)
                .withStyle(style -> style.withClickEvent(
                    new ClickEvent(ClickEvent.Action.OPEN_URL, SITE_URL)));
            server.getPlayerList().broadcastSystemMessage(msg, false);
            NpcAiLog.LOGGER.info("[网站] 局末提示已广播：{}", TEXT);
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[网站] 局末提示广播失败（不影响结算）", t);
        }
    }
}
