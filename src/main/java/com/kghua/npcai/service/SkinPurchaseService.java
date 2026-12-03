package com.kghua.npcai.service;

import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiAssetResult;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 主播专属皮肤「付费解锁」（3.4.63，10-31）。
 *
 * <p>与 {@link SkinGrantService} 的区别：那个是免费发放（好感度达标自动到手），本命令是**付费购买**——
 * 用户 10-31 口径改成了「好感度 1314 解锁购买资格 → 再花 1314 K币 + 1314 绿苹果」。
 * K币在网站侧（{@code rest_kwallets}），绿苹果是抽奖 mod 的唯一货币，只在游戏侧，
 * 所以真正的「扣绿苹果 + 解锁皮肤」必须在这里做，网站负责扣 K币与分成。
 *
 * <p>args: {settleId, targetGameId, type, skin, appleCost}
 * <ul>
 *   <li>settleId（≤128）幂等：网站超时重试/重放，重复请求返回 {@code already:true}（= 别再扣钱）；</li>
 *   <li>appleCost 1~1000000，由网站传入（价格权威在网站，mod 只执行）；</li>
 *   <li><b>已解锁</b>：直接返回 {@code already:true, charged:0}，一颗绿苹果都不扣——
 *       网站据此不产生任何 K币流水（老玩家/此前已发的不会二次收费）；</li>
 *   <li><b>余额不足</b>：{@code E_INSUFFICIENT_APPLES}，此时**什么都没发生**（网站据此退还已冻结的 K币）；</li>
 *   <li>扣绿苹果成功但解锁失败 → 当场把绿苹果加回去再抛错（绝不吞钱）；</li>
 *   <li>上游 {@code addGreenApples} 在余额不足时会**截断到 0 而不是报错**，所以必须先读后扣、
 *       扣完再比对期望值，不能只信返回值。</li>
 * </ul>
 *
 * <p>权限边界 = webbridge token（网站进程才有），不是玩家命令，不做 admin 校验。
 */
public final class SkinPurchaseService {

    /** 已处理 settleId 的 LRU（与 SkinGiftService/TradeService 同款；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    /** 单笔绿苹果上限（防网站传错量级把某个号的苹果一次扣光） */
    private static final int MAX_APPLE_COST = 1_000_000;

    private SkinPurchaseService() {}

    public static JsonObject purchase(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = str(args, "settleId");
        if (settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少 settleId");
        }
        String targetGameId = str(args, "targetGameId");
        if (targetGameId.isBlank() || targetGameId.length() > 32) {
            throw new WebException("E_VALIDATION", "玩家游戏ID无效");
        }
        String type = str(args, "type");
        String skin = str(args, "skin");
        String canonical = TradeService.canonicalType(type);
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonical)) {
            throw new WebException("E_VALIDATION", "未知的武器种类");
        }
        TradeService.requireSkinName(skin);
        if (HabiAssets.skin(canonical, skin).isEmpty()) {
            throw new WebException("E_VALIDATION", "皮肤未在游戏服务器注册：" + canonical + ":" + skin);
        }
        int appleCost;
        try {
            appleCost = args.has("appleCost") ? args.get("appleCost").getAsInt() : 0;
        } catch (Exception e) {
            throw new WebException("E_VALIDATION", "绿苹果价格不合法");
        }
        if (appleCost <= 0 || appleCost > MAX_APPLE_COST) {
            throw new WebException("E_VALIDATION", "绿苹果价格不合法：" + appleCost);
        }
        HabiAssets.requireReady();

        UUID uuid = OfflineUuid.of(targetGameId);

        // ① 重放：同一 settleId 上一次已经处理过（网站超时重试）→ 按「已拥有」回，绝不二次扣苹果
        if (hasSeen(settleId)) {
            NpcAiMod.LOGGER.info("[皮肤购买] settleId 重复（已执行过，直接返回）：{}", settleId);
            return result(true, true, 0, HabiAssets.greenApples(uuid), targetGameId, canonical, skin);
        }

        // ② 已解锁 → 不收费（老玩家 / 此前自动发放过的 / 并发第二次请求）
        if (HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin)) {
            markSeen(settleId);
            NpcAiMod.LOGGER.info("[皮肤购买] {} 已拥有 {}:{}，本次不扣费", targetGameId, canonical, skin);
            return result(false, true, 0, HabiAssets.greenApples(uuid), targetGameId, canonical, skin);
        }

        // ③ 先读后扣：上游扣款余额不足时是「截断到 0」而不是报错，必须在扣之前判
        int balance = HabiAssets.greenApples(uuid);
        if (balance < appleCost) {
            throw new WebException("E_INSUFFICIENT_APPLES",
                    "绿苹果不足：需要 " + appleCost + " 个，当前 " + balance + " 个");
        }
        int afterDebit = HabiAssets.require(HabiLotteryApi.addGreenApples(uuid, -appleCost), "绿苹果扣除失败");
        if (afterDebit != balance - appleCost) {
            // 口径对不上（存档被并发改过/上游截断）→ 尽量退回后报错，不带着不确定的数继续解锁
            refund(uuid, appleCost);
            throw new WebException("E_INTERNAL", "绿苹果余额校验失败（已退回），请重试");
        }

        // ④ 解锁；失败把绿苹果加回去
        try {
            HabiAssets.require(HabiSkinPlayerApi.unlock(uuid, canonical, skin), "皮肤解锁失败");
        } catch (WebException e) {
            if (!HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin)) {
                refund(uuid, appleCost);
                throw new WebException("E_INTERNAL", e.getMessage() + "（绿苹果已退回）");
            }
            // 并发撞车但玩家确实已拥有 → 当成功
        }

        markSeen(settleId);
        ServerPlayer online = server == null ? null : server.getPlayerList().getPlayerByName(targetGameId);
        if (online != null) {
            online.sendSystemMessage(Component.literal(
                    "§6你购买了主播专属周边皮肤：" + canonical + ":" + skin + "！"));
        }
        NpcAiMod.LOGGER.info("[皮肤购买] {} ← {}:{}（扣绿苹果 {}，余 {}）",
                targetGameId, canonical, skin, appleCost, afterDebit);
        return result(true, false, appleCost, afterDebit, targetGameId, canonical, skin);
    }

    /** 退回绿苹果（解锁失败时用）。退回本身失败只能记日志——余额已经不确定，宁可多给也不吞玩家钱。 */
    private static void refund(UUID uuid, int amount) {
        try {
            HabiLotteryApi.addGreenApples(uuid, amount);
            NpcAiMod.LOGGER.warn("[皮肤购买] 已退回绿苹果 {} 给 {}", amount, uuid);
        } catch (Throwable t) {
            NpcAiMod.LOGGER.error("[皮肤购买] 退回绿苹果失败（需人工补 {} 个给 {}）", amount, uuid, t);
        }
    }

    private static JsonObject result(boolean duplicate, boolean already, int charged, int balance,
            String targetGameId, String canonical, String skin) {
        JsonObject r = new JsonObject();
        r.addProperty("granted", !already);
        r.addProperty("already", already);
        r.addProperty("duplicate", duplicate);
        r.addProperty("charged", charged);
        r.addProperty("balance", balance);
        r.addProperty("targetGameId", targetGameId);
        r.addProperty("type", canonical);
        r.addProperty("skin", skin);
        return r;
    }

    private static boolean hasSeen(String settleId) {
        synchronized (SEEN) {
            return SEEN.containsKey(settleId);
        }
    }

    private static void markSeen(String settleId) {
        synchronized (SEEN) {
            SEEN.put(settleId, Boolean.TRUE);
        }
    }

    private static String str(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : "";
    }
}
