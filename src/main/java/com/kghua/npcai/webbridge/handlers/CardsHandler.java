package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.CardTradeService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 角色卡交易命令（网站「角色卡交易」用，09-14）：
 * snapshot（4 类阵营卡 + 自选卡数量）/ transfer（幂等批量增减，卡的权威在 mod）。
 */
public class CardsHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "cards.snapshot" -> CardTradeService.snapshot(server, HandlerUtil.requireGameId(args));
            case "cards.transfer" -> CardTradeService.transfer(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
