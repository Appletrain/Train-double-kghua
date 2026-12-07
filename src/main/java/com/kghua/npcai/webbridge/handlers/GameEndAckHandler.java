package com.kghua.npcai.webbridge.handlers;

import com.cowboymod.game.KRewardQueue;
import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * Explicit peer acknowledgment handler for {@code game.end} events ({@code game.endAck}).
 */
public class GameEndAckHandler implements CommandDispatcher.Handler {
    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws WebException {
        String roundId = args.has("roundId") && args.get("roundId").isJsonPrimitive()
            && args.getAsJsonPrimitive("roundId").isString() ? args.get("roundId").getAsString() : "";
        if (roundId.isBlank()) {
            throw new WebException("E_VALIDATION", "缺少 roundId");
        }
        JsonObject data = new JsonObject();
        data.addProperty("roundId", roundId);
        data.addProperty("removed", KRewardQueue.ack(roundId));
        return data;
    }
}
