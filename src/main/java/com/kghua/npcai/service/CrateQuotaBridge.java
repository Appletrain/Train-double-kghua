package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;

/** Map the host's immutable snapshots to the original website contract. */
public final class CrateQuotaBridge {
    private CrateQuotaBridge() {}

    public static boolean supported() {
        return LotteryQueries.available();
    }

    public static JsonArray quotaOf(String crateId) {
        return supported() ? Host.quotas(crateId) : new JsonArray();
    }

    public static JsonObject poolInfo(String crateId) {
        JsonObject out = new JsonObject();
        out.addProperty("available", false);
        if (supported()) Host.populatePool(crateId, out);
        return out;
    }

    public static JsonArray extraRewards(String crateId) {
        return supported() ? Host.extras(crateId) : new JsonArray();
    }

    private static final class Host {
        static JsonArray quotas(String id) {
            JsonArray rows = new JsonArray();
            for (var quota : LotteryPublicQueryAndSkinApi.getCrateQuotas(id)) {
                // The website historically omits disabled tiers as well as unlimited tiers.
                if (quota.maxQuota() <= 0) continue;
                JsonObject row = new JsonObject();
                row.addProperty("quality", quota.tierKey());
                row.addProperty("qualityColor", quota.qualityColor());
                row.addProperty("period", quota.period());
                row.addProperty("limit", quota.maxQuota());
                row.addProperty("produced", quota.produced());
                row.addProperty("reserved", quota.reserved());
                row.addProperty("used", quota.used());
                row.addProperty("remaining", quota.remainingQuota());
                row.addProperty("percent", quota.percent());
                row.addProperty("allows", quota.allows());
                rows.add(row);
            }
            return rows;
        }

        static void populatePool(String id, JsonObject out) {
            var pool = LotteryPublicQueryAndSkinApi.getCratePool(id).orElse(null);
            if (pool == null) return;
            out.addProperty("available", true);
            out.addProperty("enabled", pool.enabled());
            out.addProperty("archived", pool.archived());
            out.addProperty("name", pool.name());
            out.addProperty("description", pool.description());
            out.addProperty("rewardMode", pool.rewardMode());
            out.addProperty("skinDrawCount", pool.skinDrawCount());
            out.addProperty("rollCount", pool.rollCount());
            out.addProperty("minimumSkinCount", pool.minimumSkinCount());
            out.addProperty("allowSameSkinInOneOpen", pool.allowSameSkinInOneOpen());
            out.addProperty("duplicateProtection", pool.duplicateProtection());
            out.addProperty("customPool", pool.customPool());
        }

        static JsonArray extras(String id) {
            JsonArray rows = new JsonArray();
            var pool = LotteryPublicQueryAndSkinApi.getCratePool(id).orElse(null);
            if (pool == null) return rows;
            for (var reward : pool.extraRewards()) {
                JsonObject row = new JsonObject();
                row.addProperty("type", reward.type());
                row.addProperty("cardKind", reward.cardKind());
                row.addProperty("amount", reward.amount());
                row.addProperty("chance", reward.chance());
                row.addProperty("weight", reward.weight());
                row.addProperty("maxPerOpen", reward.maxPerOpen());
                rows.add(row);
            }
            return rows;
        }
    }
}
