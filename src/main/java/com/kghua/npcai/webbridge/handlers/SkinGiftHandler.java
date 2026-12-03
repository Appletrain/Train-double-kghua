package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.SkinGiftService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 皮肤赠送命令（W6 视频直播板块「送礼」，3.2.5）：
 * skin.gift = 单向把送礼人某皮肤 N 份转给收礼人（幂等 settleId；权威在 mod，网站只做 UI 与礼物动态）。
 *
 * ○ 与 {@link TradeHandler} 分开注册：那个类开头就 requireGameId(args)，而 skin.gift 的双方都在
 * fromGameId/toGameId 里，顶层 gameId 只是冗余字段——混进去会让缺字段的调用误抛 E_VALIDATION。
 */
public class SkinGiftHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "skin.gift" -> SkinGiftService.gift(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
