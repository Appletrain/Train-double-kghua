package com.kghua.npcai.service;

import com.cowboymod.kcard.KcardOwnershipCache;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiLotteryApi;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 主播专属皮肤「付费解锁」（3.4.63，10-31）。
 */
public final class SkinPurchaseService {

    private static final String LEDGER_OP = "skin.purchase";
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
            appleCost = SettlementArguments.integer(args, "appleCost", 0);
        } catch (Exception e) {
            throw new WebException("E_VALIDATION", "绿苹果价格不合法");
        }
        if (appleCost <= 0 || appleCost > MAX_APPLE_COST) {
            throw new WebException("E_VALIDATION", "绿苹果价格不合法：" + appleCost);
        }
        HabiAssets.requireReady();

        UUID uuid = OfflineUuid.of(targetGameId);
        SettlementLedger.Transaction tx = SettlementLedger.start(LEDGER_OP, settleId,
            "purchase|" + uuid + "|" + canonical + "|" + skin + "|" + appleCost);
        if (tx.duplicate()) return result(true, true, 0, HabiAssets.greenApples(uuid), targetGameId, canonical, skin);
        return tx.execute(() -> {
            HabiAssets.requireReady();
            if (HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin)) {
                tx.commit("already_unlocked;charged=0");
                return result(false, true, 0, HabiAssets.greenApples(uuid), targetGameId, canonical, skin);
            }
            // A display getter swallows IO errors as zero; mutation preflight must use the authoritative API.
            int balance = HabiLotteryApi.getGreenApples(uuid);
            if (balance < appleCost) {
                throw new WebException("E_INSUFFICIENT_APPLES",
                    "绿苹果不足：需要 " + appleCost + " 个，当前 " + balance + " 个");
            }
            tx.checkpoint("plan:balance=" + balance + ";unlocked=false");
            int afterDebit = tx.mutate("apples.debit=" + appleCost,
                () -> HabiAssets.require(HabiLotteryApi.addGreenApples(uuid, -appleCost), "绿苹果扣除失败"));
            if (afterDebit != balance - appleCost) {
                // A clamped/ambiguous debit must not be "refunded" by blindly adding the requested amount.
                throw new WebException("E_INTERNAL", "绿苹果余额校验失败，需核对扣款结果");
            }
            tx.mutate("skin.unlock", () -> HabiAssets.require(
                HabiSkinPlayerApi.unlock(uuid, canonical, skin), "皮肤解锁失败"));
            tx.commit("charged=" + appleCost + ";balance=" + afterDebit);
            tx.afterCommit("invalidate", () -> KcardOwnershipCache.invalidate(uuid));
            tx.afterCommit("notice", () -> {
                ServerPlayer online = server == null ? null : server.getPlayerList().getPlayerByName(targetGameId);
                if (online != null) online.sendSystemMessage(Component.literal(
                    "§6你购买了主播专属周边皮肤：" + canonical + ":" + skin + "！"));
            });
            NpcAiLog.LOGGER.info("[皮肤购买] {} ← {}:{}（扣绿苹果 {}，余 {}）",
                targetGameId, canonical, skin, appleCost, afterDebit);
            return result(false, false, appleCost, afterDebit, targetGameId, canonical, skin);
        });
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

    private static String str(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : "";
    }
}
