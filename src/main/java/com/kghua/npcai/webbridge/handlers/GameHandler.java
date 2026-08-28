package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.service.TrainStateService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 游戏状态命令：state。
 * - inGame（旧字段保留）：对局中聊天防窥屏——对局中玩家访问聊天板块 → 大字屏蔽。
 * - trainState：idle/selecting/running 三态（休息区状态屏 + 强关判定）。
 * - players：全部在线玩家 [{gameId, playerState}]（休息区玩家列表权威来源）。
 */
public class GameHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) {
        String trainState = TrainStateService.computeTrainState(server);

        JsonArray players = new JsonArray();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            JsonObject p = new JsonObject();
            p.addProperty("gameId", player.getGameProfile().getName());
            // 对局中死亡回休息区的玩家（habitrain 休息区）优先判 dead
            p.addProperty("playerState", TrainStateService.isPlayerResting(player)
                    ? "dead" : TrainStateService.computePlayerState(player));
            players.add(p);
        }

        JsonObject r = new JsonObject();
        r.addProperty("inGame", "running".equals(trainState));
        r.addProperty("trainState", trainState);
        r.add("players", players);
        return r;
    }
}
