package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.CommandDispatcher;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 游戏状态命令：state（服务器级对局是否进行中——SRE isRunning，任一主世界为 true；
 * 08-28 用于网站对局中聊天防窥屏：对局中玩家访问聊天板块 → 大字屏蔽）。
 */
public class GameHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) {
        boolean inGame = false;
        for (ServerLevel level : server.getAllLevels()) {
            if (SREGameWorldComponent.KEY.get(level).isRunning()) {
                inGame = true;
                break;
            }
        }
        JsonObject r = new JsonObject();
        r.addProperty("inGame", inGame);
        return r;
    }
}
