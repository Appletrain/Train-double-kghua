package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.SkinPurchaseService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 主播专属皮肤付费解锁命令（3.4.63，10-31）：skin.purchase = 网站内部命令，
 * 扣目标玩家的绿苹果 N 颗并把该皮肤解锁到账号上（离线也做，settleId 幂等）。
 *
 * ○ 单独注册：本命令没有顶层 gameId（区别于 TradeHandler），也不要求任何管理员身份
 *   （权限边界 = webbridge token，只有网站进程能调用）。K币扣款与主播分成全在网站侧。
 */
public class SkinPurchaseHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "skin.purchase" -> SkinPurchaseService.purchase(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
