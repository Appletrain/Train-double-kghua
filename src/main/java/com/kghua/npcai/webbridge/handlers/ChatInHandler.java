package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebBridge;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * chat.webIn：网站发言 → 以绑定游戏ID身份在游戏内发言。
 * 玩家在线：以玩家身份 say（withSuppressedOutput + permission(4)，展示为真实玩家聊天）；
 * 玩家离线：系统广播（游戏服在线即可，人不在游戏里也能以自己ID发言）。
 */
public class ChatInHandler implements CommandDispatcher.Handler {
    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        if (!args.has("gameId") || !args.has("content")) {
            throw new WebException("E_VALIDATION", "缺少 gameId/content");
        }
        String gameId = args.get("gameId").getAsString();
        // 只允许单行纯文本，防注入换行指令
        String content = args.get("content").getAsString()
            .replaceAll("[\\r\\n]", " ")
            .trim();
        if (content.isEmpty()) {
            throw new WebException("E_VALIDATION", "消息不能为空");
        }
        if (content.length() > 200) {
            throw new WebException("E_VALIDATION", "消息不能超过 200 字");
        }

        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            // 离线发言：系统广播到游戏聊天栏，玩家不在线也能以自己ID发言。
            // 注意第二参数必须 false：yarn PlayerManager.broadcast 把它透传给
            // sendMessageToClient(overlay)，true = actionbar（物品栏上方浮字 3 秒消失，08-28 用户反馈），
            // false = 聊天栏常驻显示。
            server.getPlayerList().broadcastSystemMessage(
                Component.literal(gameId + ": " + content), false);
            JsonObject r = new JsonObject();
            r.addProperty("sent", true);
            r.addProperty("offline", true);
            return r;
        }

        // 以玩家身份执行 say（withSuppressedOutput + permission(4) 现成模式，展示为真实玩家聊天）
        WebBridge.suppressNextChatEcho();
        try {
            CommandSourceStack source = player.createCommandSourceStack().withSuppressedOutput().withPermission(4);
            server.getCommands().performPrefixedCommand(source, "say " + content);
        } finally {
            WebBridge.clearChatEchoSuppression();
        }

        JsonObject r = new JsonObject();
        r.addProperty("sent", true);
        return r;
    }
}
