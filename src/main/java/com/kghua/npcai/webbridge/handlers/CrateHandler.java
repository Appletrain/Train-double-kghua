package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.CrateFacade;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 开箱（网站终端「开箱」页签）：
 * - {@code crate.list}：箱子目录 + 奖池预览 + 品质配额 + 我的钥匙数（离线可读）
 * - {@code crate.open}：开箱，**必须在线**（上游只接受 ServerPlayer → 离线返回
 *   {@code E_OFFLINE_PLAYER}「请先进入游戏再开箱」）
 *
 * ○ 别名命令 {@code daily.openCrate}：网站把「点箱子 = 开箱」当作同一个动作，
 * 但早期草稿里两个动作名都出现过，这里同时注册，省得前端改来改去。
 */
public class CrateHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "crate.list" -> CrateFacade.list(server, gameId);
            case "crate.open" -> CrateFacade.open(server, gameId,
                HandlerUtil.optString(args, "crateId", ""),
                HandlerUtil.optString(args, "keyId", ""));
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
