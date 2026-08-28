package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.RestNotifyService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * chat.notify：休息区游戏内通知（邀请/招募/强关提示）。
 * 只做参数透传，全部校验与 URL 拼接在 RestNotifyService（自建 OPEN_URL，白名单）。
 */
public class ChatNotifyHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        if (!"chat.notify".equals(cmd)) {
            throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        }
        return RestNotifyService.notify(server, args);
    }
}
