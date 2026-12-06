package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 绿苹果商店（网站终端「商店」页签）：shop.list / shop.buy。
 *
 * 3.0.0（09-29）新建。商店是 {@code habitrain_lottery} **1.1.48 才有**的模块
 * （1.1.43 = 当前生产版没有 {@code com.habitrain.lottery.daily.shop}）→ 全部调用走
 * {@link GreenAppleShopBridge} 反射，本类**不出现任何 1.1.48 独有类型**（详见该桥的注释）。
 *
 * ★ 用户硬约束：服务器版本不支持商店时，网站**不得报错**，只能显示「需服务器升级抽奖模组」。
 * 所以 supported=false 时 list 正常返回（只是 rows 为空 + reason=NEED_SERVER_UPGRADE），
 * 只有玩家真的去点「购买」时才抛 E_UNSUPPORTED。
 *
 * ★ 只读约束的例外：买是**扣绿苹果**的动作，属于玩家自身消费，不是「网站发放绿苹果」，
 * 与用户拍板的「绿苹果不发放、严格分离」不冲突——扣款与发货都在上游同一次调用里完成，
 * 我们不复制任何一处逻辑。
 *
 * ★ 必须在线：限购计数（limitCount/limitDays/used/resetDay）存在玩家实体上，
 * 上游的 rows/buy 都只接受 {@link ServerPlayer}。
 */
public final class ShopService {

    private ShopService() {}

    /**
     * 商店面板：`{supported, open, reason, online, balance, rows:[{id,title,description,reward,
     * kind,price,limited,limitCount,limitDays,used,resetDay,owned,buyable,blockReason}]}`
     *
     * `buyable/blockReason` 由服务端算死（已拥有 / 本期售罄 / 余额不足），网站直接按字段灰按钮，
     * 不再自己拼判定——否则「看起来能买、点了报错」的两处漂移迟早出现。
     */
    public static JsonObject list(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        boolean supported = GreenAppleShopBridge.supported();
        r.addProperty("supported", supported);
        r.addProperty("reason", GreenAppleShopBridge.reason());
        r.addProperty("open", supported && GreenAppleShopBridge.open());
        r.add("rows", new JsonArray());

        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        r.addProperty("online", player != null);
        int balance = HabiAssets.greenApples(player != null ? player.getUUID() : OfflineUuid.of(gameId));
        r.addProperty("balance", balance);
        if (!supported || player == null) {
            return r;
        }

        JsonArray rows = GreenAppleShopBridge.rows(player);
        for (var el : rows) {
            if (!el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            int price = intOf(row, "price", 0);
            boolean owned = boolOf(row, "owned");
            boolean soldOut = isSoldOut(row);
            row.addProperty("price", price);
            row.addProperty("buyable", !owned && !soldOut && balance >= price);
            row.addProperty("blockReason", owned ? "已拥有"
                : soldOut ? "本期已售罄"
                : balance < price ? "绿苹果不足" : "");
        }
        r.add("rows", rows);
        return r;
    }

    /**
     * 购买：**先本地复算一遍价格与限购**（防「页面放久了、价格/库存已变」的脏 UI），
     * 再把核对后的单价传给 {@code DailyShopService.buy}，并将返回码翻成网站错误码。
     *
     * 返回 `{itemId, count, balance, claimed}`；失败一律抛 {@link WebException}（文案为作者语义的中文）。
     */
    public static JsonObject buy(MinecraftServer server, String gameId, String itemId, Integer expectedPrice)
        throws WebException {
        if (itemId == null || itemId.isBlank()) {
            throw new WebException("E_VALIDATION", "缺少商品 id");
        }
        if (!GreenAppleShopBridge.supported()) {
            throw new WebException("E_UNSUPPORTED", "服务器未开启绿苹果商店，请等待服务器升级抽奖模组");
        }
        HabiAssets.requireReady();
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        if (player == null) {
            throw new WebException("E_OFFLINE_PLAYER", "请先进入游戏再购买");
        }

        // 脏 UI 防线：页面上的价格与当前权威价格必须一致，否则让玩家刷新后重看
        JsonObject row = findRow(player, itemId);
        return executeBuyValidated(row, expectedPrice, () -> HabiAssets.greenApples(player.getUUID()),
            authoritativePrice -> GreenAppleShopBridge.buy(player, itemId, authoritativePrice));
    }

    @FunctionalInterface
    public interface PurchaseExecutor {
        String execute(int authoritativePrice);
    }

    @FunctionalInterface
    public interface BalanceSupplier {
        int get();
    }

    /** Validated buy pipeline shared by runtime requests and self-tests. */
    public static JsonObject executeBuyValidated(
            JsonObject row,
            Integer expectedPrice,
            BalanceSupplier balanceAfter,
            PurchaseExecutor executor) throws WebException {
        if (row == null) {
            throw new WebException("E_NOT_FOUND", "该商品已下架，请刷新后重试");
        }
        String itemId = row.has("id") ? row.get("id").getAsString() : "";
        int price = intOf(row, "price", -1);
        if (price < 0) {
            throw new WebException("E_UNAVAILABLE", "暂时无法读取商品价格");
        }
        if (expectedPrice != null && expectedPrice != price) {
            throw new WebException("E_VALIDATION", "商品价格已变动（现为 " + price + " 绿苹果），请刷新后重试");
        }
        if (boolOf(row, "owned")) {
            throw new WebException("E_VALIDATION", "您已拥有该商品");
        }
        if (isSoldOut(row)) {
            throw new WebException("E_VALIDATION", "该商品本期已售罄");
        }

        String code = executor.execute(price);
        if (!"ok".equals(code)) {
            throw failure(code);
        }

        JsonObject r = new JsonObject();
        r.addProperty("itemId", itemId);
        r.addProperty("count", 1);
        r.addProperty("balance", balanceAfter.get());
        r.addProperty("claimed", true);
        return r;
    }

    // ---------- 工具 ----------

    /** 作者返回码 → 网站错误码 + 中文（文案沿用游戏内同一套语义，玩家在两端看到一致的说法） */
    private static WebException failure(String code) {
        String c = code == null ? "" : code;
        return switch (c) {
            case "unavailable" -> new WebException("E_UNSUPPORTED", "服务器未开启绿苹果商店，请等待服务器升级抽奖模组");
            case "gone" -> new WebException("E_NOT_FOUND", "该商品已下架，请刷新后重试");
            case "price_changed" -> new WebException("E_VALIDATION", "商品价格已变动，请刷新后重试");
            case "sold_out" -> new WebException("E_VALIDATION", "该商品本期已售罄");
            case "insufficient" -> new WebException("E_VALIDATION", "绿苹果不足");
            case "owned" -> new WebException("E_VALIDATION", "您已拥有该商品");
            case "in_match" -> new WebException("E_VALIDATION", "对局中无法购买，请等本局结束后再来");
            case "conflict" -> new WebException("E_VALIDATION", "商店正在被管理员修改，请稍后重试");
            case "outdated" -> new WebException("E_VALIDATION", "商店配置已更新，请刷新页面后重试");
            // broken / failed / not_writable / write_failed / malformed / 以及作者以后新增的码
            default -> {
                NpcAiLog.LOGGER.warn("[商店] 未预期的返回码: {}", c);
                yield new WebException("E_INTERNAL", "购买失败，请稍后在游戏内重试");
            }
        };
    }

    /** 当前商品行（在线时的权威行；找不到 → null） */
    private static JsonObject findRow(ServerPlayer player, String itemId) {
        for (var el : GreenAppleShopBridge.rows(player)) {
            if (!el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            if (itemId.equals(strOf(row, "id"))) {
                return row;
            }
        }
        return null;
    }

    /**
     * 限购是否已用尽。上游用 {@code limited + limitCount + used} 三个字段表达：
     * limited=true 且 limitCount>0 且 used≥limitCount → 本期售罄（网站显示「本期已售罄」）。
     * limitDays 只影响重置周期，判定上不需要。
     */
    private static boolean isSoldOut(JsonObject row) {
        return boolOf(row, "limited")
            && intOf(row, "limitCount", 0) > 0
            && intOf(row, "used", 0) >= intOf(row, "limitCount", 0);
    }

    private static String strOf(JsonObject o, String key) {
        try {
            return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static int intOf(JsonObject o, String key, int def) {
        try {
            return o.has(key) ? o.get(key).getAsInt() : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean boolOf(JsonObject o, String key) {
        try {
            return o.has(key) && o.get(key).getAsBoolean();
        } catch (Throwable t) {
            return false;
        }
    }
}
