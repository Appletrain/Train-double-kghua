package com.kghua.npcai.server.config;

import com.google.gson.JsonObject;

public class NpcAiServerConfig {
    private static final String DEFAULT_AI_API_URL = "http://127.0.0.1:8000/api/chat";
    private static final String DEFAULT_LOTTERY_REWARD_COMMAND = "sr give_lottery %1$s %2$d";

    public static String getDefaultAiApiUrl() {
        JsonObject root = ConfigFileManager.root();
        return root.has("default_ai_api_url") && root.get("default_ai_api_url").isJsonPrimitive()
            ? root.get("default_ai_api_url").getAsString()
           : DEFAULT_AI_API_URL;
    }

    public static String getLotteryRewardCommand() {
        JsonObject root = ConfigFileManager.root();
        return root.has("lottery_reward_command") && root.get("lottery_reward_command").isJsonPrimitive()
            ? root.get("lottery_reward_command").getAsString()
           : DEFAULT_LOTTERY_REWARD_COMMAND;
    }

    public static boolean isEconomyFreeMode() {
        JsonObject root = ConfigFileManager.root();
        return root.has("economy_free_mode") && root.get("economy_free_mode").isJsonPrimitive() && root.get("economy_free_mode").getAsBoolean();
    }
}
