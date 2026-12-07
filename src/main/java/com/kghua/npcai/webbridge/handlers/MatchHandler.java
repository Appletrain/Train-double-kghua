package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.match.MatchUploadQueue;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 战绩上报确认（3.2.5 / W4）。
 *
 * <p>game.matchAck {roundId}：网站把该局写入 match_* 三表（INSERT OR IGNORE，round_id 幂等）
 * 成功后回执；mod 收到后才允许把该局从磁盘待确认队列移除。未确认的条目在每次重连时全量
 * 重发——网站重复收同一 roundId 直接忽略，因此重复投递无害，只有真正落库才会止投。
 */
public class MatchHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws WebException {
        if (!args.has("roundId") || !args.get("roundId").isJsonPrimitive()
                || !args.getAsJsonPrimitive("roundId").isString()) {
            throw new WebException("E_VALIDATION", "缺少 roundId");
        }
        String roundId = args.get("roundId").getAsString();
        if (roundId.isBlank()) throw new WebException("E_VALIDATION", "缺少 roundId");
        JsonObject data = new JsonObject();
        data.addProperty("roundId", roundId);
        data.addProperty("removed", MatchUploadQueue.ack(roundId));
        return data;
    }
}
