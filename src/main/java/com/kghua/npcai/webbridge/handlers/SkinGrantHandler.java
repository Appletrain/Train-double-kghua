package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.SkinGrantService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 主播专属周边皮肤发放命令（3.4.53，10-30 网站「主播好感度」）：
 * skin.grant = 网站内部命令，把某件已注册皮肤直接解锁到目标玩家账号（离线也发，幂等）。
 *
 * ○ 单独注册：本命令没有顶层 gameId（区别于 TradeHandler），也不要求任何管理员身份
 *   （权限边界 = webbridge token，只有网站进程能调用）。
 */
public class SkinGrantHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "skin.grant" -> SkinGrantService.grant(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
