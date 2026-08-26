package com.kghua.npcai.webbridge;

import com.google.gson.JsonObject;
import com.kghua.npcai.server.config.ConfigFileManager;

/**
 * 网站互通配置：委托 ConfigFileManager 读写 config/npcai-server.json 的 web_bridge 节。
 * 模板自动迁移（npcai-server.template.json）负责补缺与版本升级；此处 getter 的默认值
 * 仅为模板缺失时的兜底（正常流程下模板/迁移已补齐，不会走到兜底）。
 */
public class WebConfig {
    public static boolean enabled() {
        JsonObject o = ConfigFileManager.webBridge();
        return !o.has("enabled") || !o.get("enabled").isJsonPrimitive() || o.get("enabled").getAsBoolean();
    }

    public static String url() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("url") && o.get("url").isJsonPrimitive() ? o.get("url").getAsString() : "ws://127.0.0.1:3000/ws";
    }

    public static String token() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("token") && o.get("token").isJsonPrimitive() ? o.get("token").getAsString() : "dev-bridge-token";
    }

    public static String serverId() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("server_id") && o.get("server_id").isJsonPrimitive() ? o.get("server_id").getAsString() : "habitatrain";
    }

    public static String serverName() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("server_name") && o.get("server_name").isJsonPrimitive() ? o.get("server_name").getAsString() : "残月哈比快车";
    }

    public static String serverDescription() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("server_description") && o.get("server_description").isJsonPrimitive() ? o.get("server_description").getAsString() : "";
    }

    public static String serverAddress() {
        JsonObject o = ConfigFileManager.webBridge();
        return o.has("server_address") && o.get("server_address").isJsonPrimitive() ? o.get("server_address").getAsString() : "zx2.sjcmc.cn:36197";
    }

    /** 当前配置快照（供线上 config.get 查询；token 不回传） */
    public static JsonObject snapshot() {
        return ConfigFileManager.snapshot();
    }

    /**
     * 线上修改配置（config.set），委托 ConfigFileManager.applyPatch 分档处理：
     * - server_name/server_description/server_address：即时生效（重连刷新网站列表）；
     * - enabled/url/token：延迟生效（写回不重连，重启生效——改错不断当前连接，可再改回来）；
     * - default_ai_api_url/lottery_reward_command：顶层字段，写回不重连（新加入玩家生效）；
     * - server_id 及其它未知键：静默忽略。
     * 返回是否成功/是否需要重连。
     */
    public static ConfigFileManager.PatchResult applyPatch(JsonObject patch) {
        return ConfigFileManager.applyPatch(patch);
    }
}
