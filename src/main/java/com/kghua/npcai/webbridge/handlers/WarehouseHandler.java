package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.WarehouseService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 账户仓库（网站终端「仓库」页签）：{@code warehouse.list}。
 *
 * 纯只读、离线可读（皮肤/角色卡/箱子/钥匙/系统道具都存在世界落盘里，不依赖玩家在线），
 * 与游戏内仓库同一份数据源、同一套中文键。网站只负责按 kind 分组渲染。
 */
public class WarehouseHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "warehouse.list" -> WarehouseService.list(server, gameId);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
