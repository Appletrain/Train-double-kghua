package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.match.MatchRecordBridge;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/** 上游 Mike 对局记录读取（12-17，网站 v38）：match.sync 只读缓存分页。 */
public class MatchSyncHandler implements CommandDispatcher.Handler {
    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws WebException {
        if (!"match.sync".equals(cmd)) {
            throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        }
        return MatchRecordBridge.sync(args);
    }
}
