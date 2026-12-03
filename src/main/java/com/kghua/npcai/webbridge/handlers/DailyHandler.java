package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.DailyTaskService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 每日任务（网站终端「每日任务」页签）：
 * - {@code daily.tasks}：任务清单 + 进度 + 获取途径（1.1.43）/商店入口（1.1.48）——**需要在线**
 * - {@code daily.claim}：领取某一项奖励——**需要在线**
 *
 * 两个都只接受在线玩家：任务进度存在玩家实体组件里（上游 {@code DailyTaskBoardService.snapshot}
 * 没有 uuid 版本），离线时 tasks 返回 {@code online:false} + 空清单，网站显示「请先进入游戏查看」。
 * 这正是「箱子未配置」「服务器版本不支持」之外第三种要给出明确文案而不是报错的情况。
 */
public class DailyHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "daily.tasks" -> DailyTaskService.tasks(server, gameId);
            case "daily.claim" -> DailyTaskService.claim(server, gameId,
                HandlerUtil.optString(args, "taskId", ""));
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
