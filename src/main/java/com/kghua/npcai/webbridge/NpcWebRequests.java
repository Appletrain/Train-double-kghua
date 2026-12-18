package com.kghua.npcai.webbridge;

import com.kghua.npcai.network.GuessingBetPacket;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;

public final class NpcWebRequests {
    private NpcWebRequests() {}

    public static void register() {
        // 快捷竞猜面板选项点击（09-09 需求 5）：C2S → 权威校验（客户端可伪造，pick 三选一 + 金额 10~50）→
        // 上行网站 predict.bet（addPredictBet 扣款下注）→ 结果经 predict.betAck 下行聊天反馈（PredictHandler）
        ServerPlayNetworking.registerGlobalReceiver(GuessingBetPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String pick = payload.pick();
                int amount = payload.amount();
                boolean valid = ("good".equals(pick) || "neutral".equals(pick) || "killer".equals(pick))
                    && amount >= 10 && amount <= 50;
                if (!valid) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c快捷竞猜参数异常，已忽略（pick=" + pick + " amount=" + amount + "）"));
                    return;
                }
                com.google.gson.JsonObject ev = new com.google.gson.JsonObject();
                ev.addProperty("type", "event");
                com.google.gson.JsonObject body = new com.google.gson.JsonObject();
                body.addProperty("type", "predict.bet");
                com.google.gson.JsonObject data = new com.google.gson.JsonObject();
                data.addProperty("gameId", player.getName().getString());
                data.addProperty("pick", pick);
                data.addProperty("amount", amount);
                body.add("data", data);
                ev.add("event", body);
                if (!WebBridge.sendReliable(ev)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c列车网站未连接，下注失败"));
                }
            });
        });
    }

    public static void start(MinecraftServer server) {
        try {
            WebBridge.start(server);
        } catch (RuntimeException failure) {
            LOGGER.error("Website bridge unavailable. NPC services remain local.", failure);
            stop();
        }
    }

    public static void stop() {
        try {
            WebBridge.stop();
        } catch (RuntimeException failure) {
            LOGGER.warn("Website bridge shutdown failed", failure);
        }
    }
}
