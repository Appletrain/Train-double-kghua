package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.storage.PlayerLotteryData;
import com.habitrain.lottery.storage.PlayerLotteryStore;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import io.wifi.starrailexpress.data.PlayerEconomyManager;
import io.wifi.starrailexpress.util.ItemSkinManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 皮肤交易服务（网站 trade.*）：
 * 挂牌数据存网站 SQLite（网页侧）；本服务的 create/buy 只做皮肤/金币的权威转移。
 * 玩家在线 → 直接调 SRE API（habitrain PlayerEconomyManagerMixin 自动双写 store + 落盘 + 回写）；
 * 玩家离线 → 走 PlayerLotteryStore UUID 版 API + 显式 flush（上线时 onPlayerJoin 自动同步）。
 * 所有写操作由 WebBridge 主线程串行派发，天然原子；buy 重校验「卖家仍持有」兜底并发重复购买。
 */
public final class TradeService {

    public static final String[] SKIN_TYPES = {"knife", "gun", "bat", "grenade"}; // gun=左轮（图标/奖池/DB 全链路零映射）
    private static final long PRICE_MIN = 1;
    private static final long PRICE_MAX = 1_000_000;

    private TradeService() {}

    /**
     * 上架前置校验（不落挂牌；挂牌由网站 SQLite 负责）：
     * 参数合法 + 经济接管激活（否则 SRE 绕过 store 会分叉）+ 玩家确实拥有该皮肤。
     */
    public static JsonObject create(MinecraftServer server, String gameId, String type, String skin, long price)
        throws WebException {
        requireTradeReady(type, skin, price);
        if (!PlayerLotteryStore.get().isTakeoverActive()) {
            throw new WebException("E_VALIDATION", "经济系统尚未就绪");
        }
        UUID uuid = OfflineUuid.of(gameId);
        if (!PlayerLotteryStore.get().isSkinUnlocked(uuid, type, skin)) {
            throw new WebException("E_VALIDATION", "您没有该皮肤，无法上架");
        }

        JsonObject r = new JsonObject();
        r.addProperty("verified", true);
        return r;
    }

    /**
     * 购买（顺序严格按需求）：
     * 1) 经济就绪 + 参数合法  2) 卖家仍持有（并发兜底）  3) 买家已有 →「您已有该皮肤！」
     * 4) 买家金币不足 →「您的金币不足！」  5) 转移：买家扣款+解锁；卖家锁定+收 95%。
     */
    public static JsonObject buy(MinecraftServer server, String buyerGameId, String sellerGameId,
            String type, String skin, long price) throws WebException {
        requireTradeReady(type, skin, price);
        if (!PlayerLotteryStore.get().isTakeoverActive()) {
            throw new WebException("E_VALIDATION", "经济系统尚未就绪");
        }
        PlayerLotteryStore store = PlayerLotteryStore.get();
        UUID buyerUuid = OfflineUuid.of(buyerGameId);
        UUID sellerUuid = OfflineUuid.of(sellerGameId);

        // 卖家仍持有（防止两个买家并发购买同一挂牌）
        if (!store.isSkinUnlocked(sellerUuid, type, skin)) {
            throw new WebException("E_NOT_FOUND", "该皮肤已被售出");
        }
        // 买家已有该皮肤
        if (store.isSkinUnlocked(buyerUuid, type, skin)) {
            throw new WebException("E_ALREADY_OWNED", "您已有该皮肤！");
        }
        // 买家金币不足
        if (store.getCoinNum(buyerUuid) < price) {
            throw new WebException("E_NO_MONEY", "您的金币不足！");
        }

        ServerPlayer buyer = server.getPlayerList().getPlayerByName(buyerGameId);
        ServerPlayer seller = server.getPlayerList().getPlayerByName(sellerGameId);
        long earned = (long) (price * 0.95);

        // ---- 买家：扣款 + 解锁（在线走 SRE API 自动双写，离线走 store + flush）----
        if (buyer != null) {
            PlayerEconomyManager.addCoinNum(buyer, (int) -price);
            PlayerEconomyManager.unlockSkinForItemType(buyer, type, skin);
        } else {
            store.addCoinNum(buyerUuid, (int) -price);
            store.unlockSkin(buyerUuid, type, skin);
            store.flush(buyerUuid);
        }

        // ---- 卖家：收 95% + 移除皮肤（若正装备该皮肤则重置 default）----
        if (seller != null) {
            if (skin.equals(PlayerEconomyManager.getEquippedSkinForItemType(seller, type))) {
                PlayerEconomyManager.setEquippedSkinForItemType(seller, type, "default");
            }
            PlayerEconomyManager.addCoinNum(seller, (int) earned);
            PlayerEconomyManager.lockSkinForItemType(seller, type, skin);
        } else {
            if (skin.equals(store.getEquipped(sellerUuid, type))) {
                store.setEquipped(sellerUuid, type, "default");
            }
            store.addCoinNum(sellerUuid, (int) earned);
            store.lockSkin(sellerUuid, type, skin);
            store.flush(sellerUuid);
        }

        JsonObject r = new JsonObject();
        r.addProperty("paid", price);
        r.addProperty("received", earned);
        r.addProperty("buyerCoins", coinOf(store, buyer, buyerUuid));
        r.addProperty("sellerCoins", coinOf(store, seller, sellerUuid));
        return r;
    }

    /** 我的仓库皮肤（文件权威，离线可读）：knife/gun/bat/grenade + 染色颜色，去 default/未解锁 */
    public static JsonObject mySkins(MinecraftServer server, String gameId) {
        PlayerLotteryData data = PlayerLotteryStore.get().getOrLoad(OfflineUuid.of(gameId));
        JsonArray arr = new JsonArray();
        // 文件里 unlocked 以 canonical key 存储（gun→revolver）；只遍历 canonical 避免 gun/revolver 双键重复
        String[] canonical = {"knife", "revolver", "bat", "grenade"};
        for (String key : canonical) {
            Map<String, Boolean> map = data.unlocked.get(key);
            if (map == null) continue;
            String type = "revolver".equals(key) ? "gun" : key; // 对外统一 gun
            for (Map.Entry<String, Boolean> e : map.entrySet()) {
                if (Boolean.TRUE.equals(e.getValue()) && !"default".equals(e.getKey())) {
                    JsonObject o = new JsonObject();
                    o.addProperty("type", type);
                    o.addProperty("skin", e.getKey());
                    o.addProperty("color", skinColorOf(type, e.getKey()));
                    arr.add(o);
                }
            }
        }
        JsonObject r = new JsonObject();
        r.add("skins", arr);
        return r;
    }

    // ---------- 工具 ----------

    /** 参数合法性（类型白名单 / 皮肤名安全 / 价格范围） */
    private static void requireTradeReady(String type, String skin, long price) throws WebException {
        boolean knownType = false;
        for (String t : SKIN_TYPES) {
            if (t.equalsIgnoreCase(type)) knownType = true;
        }
        if (!knownType) {
            throw new WebException("E_VALIDATION", "未知的武器种类");
        }
        if (skin == null || skin.isBlank()
            || skin.contains("/") || skin.contains("\\") || skin.contains(".") || skin.contains("..")
            || !skin.equals(skin.trim().toLowerCase(Locale.ROOT))) {
            throw new WebException("E_VALIDATION", "皮肤名称不合法");
        }
        if (price < PRICE_MIN || price > PRICE_MAX) {
            throw new WebException("E_VALIDATION", "价格需在 " + PRICE_MIN + "~" + PRICE_MAX + " 金币之间");
        }
    }

    /** 皮肤染色颜色（与游戏内 ItemSkinManager 同一来源；找不到给灰色 0x9E9E9E 由前端兜底展示） */
    private static int skinColorOf(String type, String skin) {
        try {
            var s = ItemSkinManager.getSkinFromName(type, skin);
            return s == null ? 0x9E9E9E : s.getColor();
        } catch (Exception e) {
            return 0x9E9E9E;
        }
    }

    private static long coinOf(PlayerLotteryStore store, ServerPlayer player, UUID uuid) {
        return player != null ? PlayerEconomyManager.getCoinNum(player) : store.getCoinNum(uuid);
    }
}
