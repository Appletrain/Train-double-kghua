package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.daily.HabiDailyTaskApi;
import com.habitrain.lottery.daily.DailyTaskBoardService;
import com.habitrain.lottery.daily.DailyTaskSnapshot;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;

/**
 * 每日任务（网站 lottery 终端的「每日任务」页签）：daily.tasks / daily.claim。
 *
 * 3.0.0（09-29）新建。换血前网站没有这一页；「绿苹果怎么来」现在是玩家最常问的问题，
 * 而任务面板正是唯一的日常产出入口，所以必须搬到网站上。
 *
 * ★ 两个版本差异（已在 {@link DailySourcesBridge} / {@link GreenAppleShopBridge} 隔离）：
 * 1.1.43 的 {@code DailyTaskSnapshot} 带 {@code sources()}（「获取途径」清单）；
 * 1.1.48 把那一块换成了商店（{@code shopOpen()/shop()}）。两者互不兼容，编译基线是 1.1.43，
 * 所以这里取 sources 走反射桥、取 shop 也走反射桥，两边都不炸。
 *
 * ★ 只读约束：任务列表/进度**必须在线**才能取（{@code DailyTaskBoardService.snapshot(ServerPlayer)}
 * 不接受 uuid，进度也存在玩家实体组件里而非世界落盘）。离线时返回 `online=false` + 空 rows，
 * 由网站显示「请先进入游戏查看每日任务」——这跟前端「不报错、给明确文案」的约定一致。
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

        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            return r;
        }

        DailyTaskSnapshot snap;
        try {
            snap = DailyTaskBoardService.snapshot(player);
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[每日任务] 读取 {} 的快照失败: {}", gameId, t.toString());
            return r;
        }
        if (snap == null) {
            return r;
        }

        r.addProperty("online", true);
        r.addProperty("epochDayUtc", snap.epochDayUtc());
        r.addProperty("greenApples", snap.greenApples());
        r.addProperty("cardTotal", snap.cardTotal());

        JsonArray tasks = new JsonArray();
        List<DailyTaskSnapshot.TaskRow> rows = snap.tasks();
        if (rows != null) {
            for (DailyTaskSnapshot.TaskRow row : rows) {
                if (row == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", row.id() == null ? "" : row.id());
                o.addProperty("title", row.title() == null ? "" : row.title());
                o.addProperty("description", row.description() == null ? "" : row.description());
                o.addProperty("reward", row.reward() == null ? "" : row.reward());
                o.addProperty("progress", row.progress());
                o.addProperty("target", row.target());
                o.addProperty("claimed", row.claimed());
                // 能否领取由服务端算死，网站不再自己比 progress/target（避免两处判定漂移）
                o.addProperty("claimable",
                    !row.claimed() && row.target() > 0 && row.progress() >= row.target());
                tasks.add(o);
            }
        }
        r.add("tasks", tasks);

        // 「获取途径」/商店：同一块位置的两种版本形态（网站按 shop.supported 决定显示哪个）
        r.add("sources", DailySourcesBridge.read(snap));
        r.add("shop", shopSummary());

        // 卡片数量明细（卡包里那几种）——网站任务页右侧小字用得上
        JsonObject cards = new JsonObject();
        Map<String, Integer> cardMap = snap.cards();
        if (cardMap != null) {
            for (Map.Entry<String, Integer> e : cardMap.entrySet()) {
                if (e.getKey() == null) continue;
                cards.addProperty(e.getKey(), e.getValue() == null ? 0 : e.getValue());
            }
        }
        r.add("cards", cards);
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
