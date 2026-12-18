package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.daily.HabiDailyTaskApi;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 每日任务（网站 lottery 终端的「每日任务」页签）：daily.tasks / daily.claim。
 *
 * 3.0.0（09-29）新建。换血前网站没有这一页；「绿苹果怎么来」现在是玩家最常问的问题，
 * 而任务面板正是唯一的日常产出入口，所以必须搬到网站上。
 *
 * 保留网站的 sources 空数组，当前宿主改用商店入口。任务只显示在线玩家的服务端快照。
 */
public final class DailyTaskService {

    private DailyTaskService() {}

    /**
     * 每日任务面板：`{online, epochDayUtc, greenApples, cardTotal, tasks:[{id,title,description,
     * reward,progress,target,claimed}], sources:[{category,title,detail}], shop:{supported,open,rows:[…]}}`
     *
     * sources 与 shop 是同一块位置的两种版本形态，都下发（各自在不支持的版本上为空），
     * 网站按 `shop.supported` 决定显示哪一个。
     */
    public static JsonObject tasks(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        r.addProperty("online", false);
        r.addProperty("epochDayUtc", 0L);
        r.addProperty("greenApples", 0);
        r.addProperty("cardTotal", 0);
        r.add("tasks", new JsonArray());
        r.add("sources", new JsonArray());
        // 商店只报「有没有 / 开没开」，商品清单由 shop.list 单独取（本站页签才需要）
        r.add("shop", shopSummary());

        DailySourcesBridge.populate(server.getPlayerList().getPlayerByName(gameId), r);
        return r;
    }

    /**
     * 领取任务奖励（**必须在线**）：转调 {@code HabiDailyTaskApi.claim(player, 资源位置)}。
     * 上游在同一个调用里判进度、置已领、发奖励（绿苹果/卡/箱子），我们只做参数校验与中文兜底。
     */
    public static JsonObject claim(MinecraftServer server, String gameId, String taskId)
        throws WebException {
        if (taskId == null || taskId.isBlank()) {
            throw new WebException("E_VALIDATION", "缺少任务 id");
        }
        HabiAssets.requireReady();
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            throw new WebException("E_OFFLINE_PLAYER", "请先进入游戏再领取任务奖励");
        }

        ResourceLocation id;
        try {
            id = ResourceLocation.parse(taskId);
        } catch (Throwable t) {
            throw new WebException("E_VALIDATION", "任务 id 格式不正确");
        }

        boolean ok;
        try {
            ok = HabiDailyTaskApi.claim(player, id);
        } catch (Throwable t) {
            NpcAiLog.LOGGER.error("[每日任务] {} 领取 {} 失败", gameId, taskId, t);
            throw new WebException("E_INTERNAL", "领取失败，请稍后在游戏内重试");
        }
        if (!ok) {
            // 上游只回布尔，没有原因：进度不足/已领过/未注册 都落在这里
            throw new WebException("E_VALIDATION", "该任务当前无法领取（进度未满或已领取过）");
        }

        JsonObject r = new JsonObject();
        r.addProperty("claimed", true);
        r.addProperty("taskId", taskId);
        r.addProperty("greenApples", HabiAssets.greenApples(player.getUUID()));
        return r;
    }

    /** 商店有无/开关：只给任务页判断「sources 那一块该显示获取途径还是商店入口」用 */
    private static JsonObject shopSummary() {
        JsonObject shop = new JsonObject();
        boolean supported = GreenAppleShopBridge.supported();
        shop.addProperty("supported", supported);
        shop.addProperty("open", supported && GreenAppleShopBridge.open());
        shop.addProperty("reason", GreenAppleShopBridge.reason());
        return shop;
    }
}
