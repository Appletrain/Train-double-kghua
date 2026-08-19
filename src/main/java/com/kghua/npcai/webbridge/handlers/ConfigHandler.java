package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebBridge;
import com.kghua.npcai.webbridge.WebConfig;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 线上改配置（网站管理后台直改游戏服 config/npcai-server.json，无需动面板服文件）：
 * - config.get：读当前 web_bridge 配置快照（server_id/name/description/address/enabled/url）
 * - config.set：管理员修改 server_name/server_description/server_address → 写入文件 →
 *   强制重连（新 hello 携带新值刷新网站服务器列表）
 * 白名单仅 name/description/address；enabled/url/token 不可线上改，防改坏断连锁死。
 */
public class ConfigHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "config.get" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield WebConfig.snapshot();
            }
            case "config.set" -> {
                HandlerUtil.requireAdmin(server, gameId);
                JsonObject patch = args.has("patch") && args.get("patch").isJsonObject()
                    ? args.getAsJsonObject("patch") : new JsonObject();
                if (!WebConfig.applyPatch(patch)) {
                    throw new WebException("E_INTERNAL", "配置写入失败，请稍后再试");
                }
                WebBridge.forceReconnect();
                yield WebConfig.snapshot();
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
