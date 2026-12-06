package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.mailbridge.MailRewardQueue;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * Explicit peer acknowledgment handler for {@code mail.reward} events ({@code mail.rewardAck}).
 */
public class MailRewardAckHandler implements CommandDispatcher.Handler {
    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws WebException {
        String mailId = args.has("mailId") && args.get("mailId").isJsonPrimitive()
                && args.getAsJsonPrimitive("mailId").isString() ? args.get("mailId").getAsString() : "";
        String gameId = args.has("gameId") && args.get("gameId").isJsonPrimitive()
                && args.getAsJsonPrimitive("gameId").isString() ? args.get("gameId").getAsString() : "";
        if (mailId.isBlank() || gameId.isBlank()) {
            throw new WebException("E_VALIDATION", "缺少 mailId 或 gameId，禁止宽泛确认");
        }
        JsonObject data = new JsonObject();
        data.addProperty("mailId", mailId);
        data.addProperty("removed", MailRewardQueue.ack(mailId, gameId));
        return data;
    }
}
