package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;
import net.minecraft.server.level.ServerPlayer;

/** Server-side shop facade. An unavailable host is a capability response, not an endpoint error. */
public final class GreenAppleShopBridge {
    private GreenAppleShopBridge() {}

    public static boolean supported() {
        return LotteryQueries.available();
    }

    public static String reason() {
        return supported() ? "" : "NEED_SERVER_UPGRADE";
    }

    public static boolean open() {
        try {
            return supported() && Host.open();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static JsonArray rows(ServerPlayer player) {
        if (!supported() || player == null) return new JsonArray();
        try {
            return Host.rows(player);
        } catch (RuntimeException | LinkageError unavailable) {
            return new JsonArray();
        }
    }

    /** Keep the price shown to the buyer and all shop result codes, including price_changed. */
    public static String buy(ServerPlayer player, String itemId, int expectedPrice) {
        if (!supported()) return "unavailable";
        try {
            return Host.buy(player, itemId, expectedPrice);
        } catch (RuntimeException | LinkageError failure) {
            return "failed";
        }
    }

    private static final class Host {
        static boolean open() {
            return LotteryPublicQueryAndSkinApi.isDailyShopOpen();
        }

        static String buy(ServerPlayer player, String id, int price) {
            return LotteryPublicQueryAndSkinApi.tryBuyDailyOffer(player, id, price);
        }

        static JsonArray rows(ServerPlayer player) {
            JsonArray rows = new JsonArray();
            for (var item : LotteryPublicQueryAndSkinApi.getDailyOffers(player.getUUID())) {
                JsonObject row = new JsonObject();
                row.addProperty("id", item.offerId());
                row.addProperty("title", item.title());
                row.addProperty("description", item.description());
                row.addProperty("reward", item.reward());
                row.addProperty("kind", item.kind());
                row.addProperty("price", item.priceAmount());
                row.addProperty("limited", item.limited());
                row.addProperty("limitCount", item.limitCount());
                row.addProperty("limitDays", item.limitDays());
                row.addProperty("used", item.used());
                row.addProperty("resetDay", item.resetDay());
                row.addProperty("owned", item.alreadyPurchased());
                rows.add(row);
            }
            return rows;
        }
    }
}
