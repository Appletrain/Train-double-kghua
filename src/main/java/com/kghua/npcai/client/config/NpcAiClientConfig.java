package com.kghua.npcai.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.client.ClientCache;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

public class NpcAiClientConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_AI_API_URL = "http://127.0.0.1:8000/api/chat";
    private static final String DEFAULT_COZE_API_URL = "https://api.coze.cn/v3/chat";
    private static String cachedAiApiUrl = "http://127.0.0.1:8000/api/chat";
    private static String cachedProvider = "rag";
    private static String cachedCozeApiUrl = "https://api.coze.cn/v3/chat";
    private static String cachedCozeToken = "";
    private static String cachedCozeBotId = "";
    private static boolean loaded = false;

    public static String getProvider() {
        loadIfNeeded();
        return cachedProvider;
    }

    public static String getAiApiUrl() {
        loadIfNeeded();
        String serverDefault = ClientCache.getServerDefaultAiApiUrl();
        return !isCustomized() && serverDefault != null && !serverDefault.isEmpty() ? serverDefault : cachedAiApiUrl;
    }

    public static String getCozeApiUrl() {
        loadIfNeeded();
        return cachedCozeApiUrl;
    }

    public static String getCozeToken() {
        loadIfNeeded();
        return cachedCozeToken;
    }

    public static String getCozeBotId() {
        loadIfNeeded();
        return cachedCozeBotId;
    }

    public static boolean isCustomized() {
        loadIfNeeded();
        Path path = getConfigPath();
        if (!Files.exists(path)) {
            return false;
        } else {
            try {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                if (obj.has("customized") && obj.get("customized").isJsonPrimitive()) {
                    return obj.get("customized").getAsBoolean();
                }

                if (obj.has("ai_api_url") && obj.get("ai_api_url").isJsonPrimitive()) {
                    return !"http://127.0.0.1:8000/api/chat".equals(obj.get("ai_api_url").getAsString());
                }
            } catch (Exception e) {
            }

            return false;
        }
    }

    private static synchronized void loadIfNeeded() {
        if (!loaded) {
            Path path = getConfigPath();
            if (Files.exists(path)) {
                try {
                    String json = Files.readString(path, StandardCharsets.UTF_8);
                    JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                    if (obj.has("ai_api_url") && obj.get("ai_api_url").isJsonPrimitive()) {
                        cachedAiApiUrl = obj.get("ai_api_url").getAsString();
                    }

                    if (obj.has("provider") && obj.get("provider").isJsonPrimitive()) {
                        cachedProvider = obj.get("provider").getAsString();
                    }

                    if (obj.has("coze_api_url") && obj.get("coze_api_url").isJsonPrimitive()) {
                        cachedCozeApiUrl = obj.get("coze_api_url").getAsString();
                    }

                    if (obj.has("coze_token") && obj.get("coze_token").isJsonPrimitive()) {
                        cachedCozeToken = obj.get("coze_token").getAsString();
                    }

                    if (obj.has("coze_bot_id") && obj.get("coze_bot_id").isJsonPrimitive()) {
                        cachedCozeBotId = obj.get("coze_bot_id").getAsString();
                    }
                } catch (Exception e) {
                }
            } else {
                saveDefault(path);
            }

            loaded = true;
        }
    }

    private static void saveDefault(Path path) {
        try {
            Files.createDirectories(path.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty("ai_api_url", "http://127.0.0.1:8000/api/chat");
            obj.addProperty("customized", false);
            obj.addProperty("provider", "rag");
            obj.addProperty("coze_api_url", "https://api.coze.cn/v3/chat");
            obj.addProperty("coze_token", "");
            obj.addProperty("coze_bot_id", "");
            obj.addProperty("_comment", "设置 customized 为 true 可强制使用本地 ai_api_url，忽略服务端下发的默认值；provider 可选 rag 或 coze");
            Files.writeString(path, GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (IOException e) {
        }
    }

    private static Path getConfigPath() {
        return FabricLoader.getInstance().getGameDir().resolve("config").resolve("npcai-client.json");
    }
}
