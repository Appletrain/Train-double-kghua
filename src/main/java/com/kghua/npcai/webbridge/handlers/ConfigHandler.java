package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.server.config.ConfigFileManager;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebBridge;
import com.kghua.npcai.webbridge.WebConfig;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 线上改配置（网站管理后台直改游戏服 config/npcai-server.json，无需动面板服文件）：
 * - config.get：读当前配置快照（server_id/name/description/address/enabled/url/template_version/
 *   default_ai_api_url/lottery_reward_command，不含 token）
 * - config.set：管理员按白名单改配置 → 写回文件 → 分档生效：
 *   ① server_name/server_description/server_address：即时生效，写回后强制重连
 *     （新 hello 携带新值刷新网站服务器列表）；
 *   ② enabled/url/token：延迟生效，写回不重连（重启生效——改错不断当前连接，可再改回来）；
 *   ③ default_ai_api_url/lottery_reward_command：顶层字段，写回不重连（新加入玩家生效）；
 *   ④ server_id 及其它未知键：静默忽略。
 * patch 中无任何合法字段 → E_VALIDATION（区别于真正的 IO 失败）。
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
                ConfigFileManager.PatchResult result = WebConfig.applyPatch(patch);
                if (!result.ok()) {
                    throw new WebException("E_VALIDATION", "配置项无效，请检查后重试");
                }
                if (result.reconnect()) {
                    CommandDispatcher.afterResponse(WebBridge::forceReconnect);
                }
                yield WebConfig.snapshot();
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
