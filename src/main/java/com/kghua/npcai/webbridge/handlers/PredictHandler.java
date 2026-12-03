package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.network.OpenGuessingPanelPacket;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 列车竞猜下行（09-09 需求 5）：
 * - predict.panel：网站收到 mod 的 predict.open（/playnpc Guessing 触发）后回发，data = {gameId,
 *   amount, balance, expireMs} → 把 S2C OpenGuessingPanelPacket 发给对应玩家（玩家名即 gameId）。
 * - predict.betAck：玩家在面板点选项（C2S GuessingBetPacket → mod 上行 predict.bet）后，网站把
 *   下注结果回发 → 聊天栏反馈（成功/本局已下注/K币不足等）。
 * 两命令都要先确认玩家在线（离线 → 静默忽略，面板本来就是给在线目标的）。
 */
public class PredictHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = args.has("gameId") ? args.get("gameId").getAsString() : "";
        if (gameId.isEmpty()) {
            throw new WebException("E_VALIDATION", "缺少 gameId");
        }
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            return ok("玩家不在线，忽略: " + gameId);
        }

        switch (cmd) {
            case "predict.panel" -> {
                if (!args.has("amount") || !args.has("balance")) {
                    throw new WebException("E_VALIDATION", "predict.panel 需 amount/balance");
                }
                int amount = args.get("amount").getAsInt();
                int balance = args.get("balance").getAsInt();
                int expireMs = args.has("expireMs") ? args.get("expireMs").getAsInt() : 10_000;
                if (expireMs < 1_000 || expireMs > 60_000) expireMs = 10_000; // 防御：异常值回退 10s
                ServerPlayNetworking.send(player, new OpenGuessingPanelPacket(amount, balance, expireMs));
                return ok("面板已发送: " + gameId);
            }
            case "predict.betAck" -> {
                boolean okFlag = !args.has("ok") || args.get("ok").getAsBoolean();
                String msg = args.has("msg") ? args.get("msg").getAsString() : "";
                int balance = args.has("balance") ? args.get("balance").getAsInt() : -1;
                String pick = args.has("pick") ? args.get("pick").getAsString() : "";
                String label = switch (pick) {
                    case "good" -> "好人获胜";
                    case "neutral" -> "中立获胜";
                    case "killer" -> "杀手获胜";
                    default -> pick;
                };
                int amount = args.has("amount") ? args.get("amount").getAsInt() : 0;
                if (okFlag) {
                    player.sendSystemMessage(Component.literal("§a已参与列车竞猜：下注「" + label + "」" + amount + " K币"
                        + (balance >= 0 ? "，当前余额 " + balance + " K币" : "") + "（结算后到账）"));
                } else {
                    String code = args.has("code") ? args.get("code").getAsString() : "";
                    String reason = switch (code) {
                        case "E_ALREADY" -> "本局已经下过注了";
                        case "E_NO_MONEY" -> "K币余额不足（需 " + amount + " K币）";
                        default -> msg.isEmpty() ? "下注失败" : msg;
                    };
                    player.sendSystemMessage(Component.literal("§c快捷竞猜下注失败：" + reason
                        + (balance >= 0 ? "（当前余额 " + balance + " K币）" : "")));
                }
                return ok("已反馈: " + gameId);
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        }
    }

    private static JsonObject ok(String msg) {
        JsonObject d = new JsonObject();
        d.addProperty("note", msg);
        return d;
    }
}
