package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;
import com.kghua.npcai.NpcAiLog;
import net.minecraft.server.level.ServerPlayer;

/** The daily board replaced legacy sources with a shop. Keep the empty sources array for old clients. */
public final class DailySourcesBridge {
    private DailySourcesBridge() {}

    public static void populate(ServerPlayer player, JsonObject board) {
        if (player == null || !LotteryQueries.available()) return;
        try {
            Host.populate(player, board);
        } catch (RuntimeException | LinkageError failure) {
            NpcAiLog.LOGGER.warn("[每日任务] 读取 {} 的快照失败", player.getUUID(), failure);
        }
    }

    private static final class Host {
        static void populate(ServerPlayer player, JsonObject board) {
            var snapshot = LotteryPublicQueryAndSkinApi.getDailyBoard(player.getUUID()).orElse(null);
            if (snapshot == null) return;
            JsonArray tasks = new JsonArray();
            for (var task : snapshot.tasks()) {
                JsonObject row = new JsonObject();
                row.addProperty("id", task.id());
                row.addProperty("title", task.title());
                row.addProperty("description", task.description());
                row.addProperty("reward", task.reward());
                row.addProperty("progress", task.progress());
                row.addProperty("target", task.target());
                row.addProperty("claimed", task.claimed());
                row.addProperty("claimable", !task.claimed() && task.target() > 0 && task.progress() >= task.target());
                tasks.add(row);
            }
            JsonObject cards = new JsonObject();
            snapshot.cards().forEach(cards::addProperty);
            board.addProperty("online", true);
            board.addProperty("epochDayUtc", snapshot.epochDayUtc());
            board.addProperty("greenApples", snapshot.greenApples());
            board.addProperty("cardTotal", snapshot.cardTotal());
            board.add("tasks", tasks);
            board.add("cards", cards);
        }
    }
}
