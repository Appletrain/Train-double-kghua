package com.cowboymod.kcard;

import com.cowboymod.kcard.network.KcardSyncHoldingsS2C;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 网站 → mod：{@code kcard.holdings}（该玩家持有中的传说变体列表，来自网站 kcard_holdings 只读查询）。
 *
 * <p>落点三件事（顺序有讲究）：
 * <ol>
 *   <li>写展示缓存（非动作凭据）；</li>
 *   <li>定向回发 S2C 给 gameId 本人（打开/刷新浏览界面）——只发给该玩家，别人收不到；</li>
 *   <li>补发挂起召唤（{@link KcardSummonService#onHoldings}）——必须在写缓存之后。</li>
 * </ol>
 * 玩家离线 → 静默忽略（界面本来就是给在线玩家的；缓存不写，避免过期数据滞留）。
 * 单条脏数据只跳过该条不拖垮整包——网站将来加卡/加字段时旧 mod 不崩。
 */
public class KcardWebHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = args.has("gameId") ? args.get("gameId").getAsString() : "";
        if (gameId.isEmpty()) {
            throw new WebException("E_VALIDATION", "缺少 gameId");
        }
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            return ok("玩家不在线，忽略: " + gameId);
        }

        List<KcardSyncHoldingsS2C.Entry> entries = new ArrayList<>();
        boolean complete = isAuthoritativeSnapshot(args);
        Set<String> keys = new HashSet<>();
        JsonArray items = args.has("items") && args.get("items").isJsonArray()
            ? args.getAsJsonArray("items") : new JsonArray();
        for (JsonElement el : items) {
            try {
                JsonObject o = el.getAsJsonObject();
                KcardVariant v = new KcardVariant(
                    o.get("cardId").getAsString(),
                    o.get("finish").getAsString(),
                    o.get("back").getAsString(),
                    // fx（10-10 批次九）：网站传 "none"/"star"/"dot"，缺字段按旧回包兜底为空
                    o.has("fx") && !o.get("fx").isJsonNull() ? o.get("fx").getAsString() : "");
                int count = 1;
                if (o.has("count")) {
                    if (!o.get("count").isJsonPrimitive() || !o.getAsJsonPrimitive("count").isNumber())
                        throw new IllegalArgumentException("Invalid holding count");
                    count = o.get("count").getAsBigDecimal().intValueExact();
                } else {
                    complete = false; // Legacy count defaults are for display only.
                }
                if (count < 0) complete = false;
                if (count <= 0) continue;
                entries.add(new KcardSyncHoldingsS2C.Entry(v, count));
                keys.add(v.key());
            } catch (Exception ignored) {
                complete = false; // 可展示其余条目，但不完整快照不得授权动作。
            }
        }

        // 展示柜上下文（10-06）：网站把 query 的 dimension+x/y/z 原样带回（不传打包 long——
        // JSON number 到 Node 掉 53 位精度），这里重组 pos 并二次验维度（回包在途换了维度即视为
        // 无柜子上下文）。0 = 普通打开。
        long pos = 0L;
        if (args.has("dimension") && args.has("x") && args.has("y") && args.has("z")) {
            String dim = args.get("dimension").getAsString();
            if (player.level().dimension().location().toString().equals(dim)) {
                pos = new net.minecraft.core.BlockPos(
                    args.get("x").getAsInt(), args.get("y").getAsInt(), args.get("z").getAsInt()).asLong();
            }
        }

        String rid = args.has("rid") && !args.get("rid").isJsonNull()
            ? args.get("rid").getAsString() : ""; // 数字reqId仅兼容展示，不能替代opaque rid
        long version = complete ? authorizationVersion(args) : -1L;
        if (!KcardOwnershipCache.acceptHoldings(player.getUUID(), rid, version, keys)) {
            return ok("忽略过期持有回包: " + gameId);
        }
        ServerPlayNetworking.send(player, new KcardSyncHoldingsS2C(entries, pos));
        KcardSummonService.onHoldings(player, rid);
        return ok("已下发 " + entries.size() + " 个传说变体: " + gameId);
    }

    /** A legacy/partial/error snapshot may be displayed but is never an action credential. */
    static boolean isAuthoritativeSnapshot(JsonObject args) {
        if (!args.has("items") || !args.get("items").isJsonArray()
                || (args.has("error") && !args.get("error").isJsonNull())) return false;
        for (JsonElement el : args.getAsJsonArray("items")) {
            if (!el.isJsonObject()) return false;
            JsonObject item = el.getAsJsonObject();
            for (String field : List.of("cardId", "finish", "back", "fx")) {
                if (!item.has(field) || !item.get(field).isJsonPrimitive()
                        || !item.getAsJsonPrimitive(field).isString()) return false;
            }
            if (!item.has("count") || !item.get("count").isJsonPrimitive()
                    || !item.getAsJsonPrimitive("count").isNumber()) return false;
            try {
                if (item.get("count").getAsBigDecimal().intValueExact() < 0) return false;
            } catch (ArithmeticException | NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /** Version numbers must be nonnegative exact JSON integers, not truncated floats. */
    static long authorizationVersion(JsonObject args) {
        JsonElement value = args.has("version") ? args.get("version") : args.get("ledgerVersion");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return -1L;
        try {
            long version = value.getAsBigDecimal().longValueExact();
            return version < 0 ? -1L : version;
        } catch (ArithmeticException | NumberFormatException e) {
            return -1L;
        }
    }

    private static JsonObject ok(String msg) {
        JsonObject d = new JsonObject();
        d.addProperty("note", msg);
        return d;
    }
}
