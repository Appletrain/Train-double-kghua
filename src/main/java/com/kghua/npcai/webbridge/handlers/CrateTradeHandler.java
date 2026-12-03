package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.CrateTradeService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 开箱交易命令（网站「开箱交易」用，3.0.0 / 09-29）：
 * snapshot（箱子/钥匙库存，离线可读）/ transfer（幂等批量搬运 crate/key，库存权威在 mod）。
 *
 * ○ 与 {@link CrateHandler} 分开注册是**有意**的：那个类开头就 requireGameId(args)，
 * 而 crate.transfer 的 args 里根本没有 gameId 字段（gameId 在 items 的每一项里），混进去会误抛 E_VALIDATION。
 */
public class CrateTradeHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "crate.snapshot" -> CrateTradeService.snapshot(server, HandlerUtil.requireGameId(args));
            case "crate.transfer" -> CrateTradeService.transfer(server, args);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
