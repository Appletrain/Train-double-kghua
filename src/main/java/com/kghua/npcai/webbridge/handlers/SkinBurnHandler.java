package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.SkinBurnService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 皮肤官方回收命令（3.4.99，11-16 网站交易「官方回收」）：
 * {@code skin.burn} = 把玩家名下某皮肤 N 份从存档销毁（K币由网站侧账本结算，mod 不碰货币）。
 *
 * <p>与 {@link TradeHandler} 分开注册：那个类开头就 requireGameId(args)，破坏性命令也不该混进
 * 交易命令族；与 {@code skin.gift} 同形的独立小 handler。
 */
public class SkinBurnHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "skin.burn" -> SkinBurnService.burn(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
