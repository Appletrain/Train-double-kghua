package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.LotteryService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 抽奖终端总览：lottery.state（绿苹果余额 + 未读邮件 + 各页签可用性）。
 *
 * <h2>3.0.0（09-29）删掉的三个命令</h2>
 * {@code lottery.roll} / {@code lottery.exchange} / {@code lottery.exchangeAll} 全部下线。
 * 它们背后是 {@code LotteryManager}（卡池抽卡）与 {@code CoinToDrawService}（金币买抽数），
 * 而这两个类在 1.1.43 里**已被上游删除**——留着注册的话每次调用都会 NoSuchMethodError，
 * 被 dispatch 的 Throwable 兜底成 E_INTERNAL 日志刷屏。
 * 新玩法（开箱 / 每日任务 / 商店）各自有独立命令，见 CrateHandler / DailyHandler / ShopHandler。
 *
 * lottery.history 早在 2.6.1 就已删除（作者玩家 API 有意不暴露历史读取，网站也没有 UI 在用）。
 */
public class LotteryHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "lottery.state" -> LotteryService.state(server, gameId);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
