package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.LotteryService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 抽奖命令（与游戏内同源）：
 * state（卡池+经济，离线可读）/ roll（单抽十连，必须在线）/ exchange（160金=1次，必须在线）
 * history（habitrain 抽奖记录，离线可读）
 */
public class LotteryHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "lottery.state" -> LotteryService.state(server, gameId);
            case "lottery.roll" -> LotteryService.roll(server, gameId,
                (int) HandlerUtil.optLong(args, "poolId", -1),
                (int) HandlerUtil.optLong(args, "count", 1));
            case "lottery.exchange" -> LotteryService.exchange(server, gameId);
            case "lottery.history" -> LotteryService.history(server, gameId);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
