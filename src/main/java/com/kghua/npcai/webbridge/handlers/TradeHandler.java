package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.TradeService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 皮肤交易命令：
 * create（上架前置校验：持有+经济就绪）/ buy（五步转移：已有/金币不足/扣款解锁/卖家收95%）
 * myskins（我的仓库皮肤，离线可读）
 */
public class TradeHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "trade.create" -> TradeService.create(server, gameId,
                args.has("type") ? args.get("type").getAsString() : "",
                args.has("skin") ? args.get("skin").getAsString() : "",
                HandlerUtil.optLong(args, "price", 0));
            case "trade.buy" -> TradeService.buy(server, gameId,
                args.has("sellerGameId") ? args.get("sellerGameId").getAsString() : "",
                args.has("type") ? args.get("type").getAsString() : "",
                args.has("skin") ? args.get("skin").getAsString() : "",
                HandlerUtil.optLong(args, "price", 0));
            case "trade.myskins" -> TradeService.mySkins(server, gameId);
            case "trade.orders" -> TradeService.orders(server, gameId);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
