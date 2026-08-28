package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.service.RestEconomyService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * economy.add：休息区金币结算权威执行（游戏服务内部调用，网站不暴露给玩家的路由——
 * 天然防玩家滥用）。settleId 幂等；minBalance 整批校验；在线/离线双写。
 * 入参 {settleId, items:[{gameId, delta, minBalance?}]}
 */
public class EconomyHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        switch (cmd) {
            case "economy.add": {
                String settleId = args.has("settleId") ? args.get("settleId").getAsString() : "";
                JsonArray items = args.has("items") && args.get("items").isJsonArray()
                    ? args.getAsJsonArray("items") : new JsonArray();
                JsonObject r = RestEconomyService.apply(server, settleId, items);
                r.addProperty("duplicate", !r.has("applied") || !r.get("applied").getAsBoolean());
                return r;
            }
            case "economy.balance": {
                JsonArray gameIds = args.has("gameIds") && args.get("gameIds").isJsonArray()
                    ? args.getAsJsonArray("gameIds") : new JsonArray();
                return RestEconomyService.balance(server, gameIds);
            }
            default:
                throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        }
    }
}
