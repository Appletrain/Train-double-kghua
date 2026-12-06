package com.kghua.npcai.service;

import com.google.gson.JsonObject;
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
 * 主播专属周边皮肤发放（3.4.53，10-30 网站「主播好感度」）。
 *
 * <p>与 {@link SkinGiftService}（玩家之间的皮肤送礼）的区别：<b>无送礼人</b>——网站好感度达标后，
 * 由网站内部直接把这件皮肤解锁到目标玩家账号（离线也发），不消耗任何人的持有、不碰货币。
 *
 * <p>args: {settleId, targetGameId, type, skin}
 * <ul>
 *   <li>这是**网站内部命令**，权限边界就是 webbridge token：不做玩家/admin 校验（网站自动发放时
 *       没有可冒用的管理员身份），也绝不暴露成任何 HTTP 路由；</li>
 *   <li>幂等：稳定 settleId 绑定参数与结果，已解锁可提交为无扣费结果；异常写入需核对；</li>
 *   <li>皮肤必须在该游戏服已注册（{@link HabiAssets#skin}），未注册 → E_VALIDATION（网站据此记 error）。</li>
 * </ul>
 */
public final class SkinGrantService {

    private SkinGrantService() {}

    public static JsonObject grant(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = str(args, "settleId");
        SettlementLedger.requireSettleId(settleId);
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

        // 在线玩家用真实 UUID，离线走名字索引/MD5 兜底（与皮肤送礼同一口径）
        UUID target = OfflineUuid.of(targetGameId);
        SettlementLedger.Transaction tx = SettlementLedger.start("skin.grant", settleId,
            "grant|" + target + "|" + canonical + "|" + skin);
        if (tx.duplicate()) return result(false, true, targetGameId, canonical, skin);
        return tx.execute(() -> {
            HabiAssets.requireReady();
            if (HabiSkinPlayerApi.isUnlocked(target, canonical, skin)) {
                tx.commit("already_unlocked");
                return result(false, true, targetGameId, canonical, skin);
            }
            tx.mutate("target.unlock", () -> HabiAssets.require(
                HabiSkinPlayerApi.unlock(target, canonical, skin), "皮肤发放失败"));
            tx.commit("granted");
            tx.afterCommit("invalidate", () -> com.cowboymod.kcard.KcardOwnershipCache.invalidate(target));
            tx.afterCommit("notice", () -> {
                ServerPlayer online = server == null ? null : server.getPlayerList().getPlayerByName(targetGameId);
                if (online != null) online.sendSystemMessage(Component.literal(
                    "§6你获得了主播专属周边皮肤：" + canonical + ":" + skin + "！"));
            });
            return result(true, false, targetGameId, canonical, skin);
        });
    }

    /**
     * 游戏内管理员命令 {@code /cowboy skin give ...} 的后端（3.4.55，用户 10-30 测试需求）。
     *
     * <p>与 {@link #grant} 同一套校验，差别只有两点：
     * <ul>
     *   <li>目标必须在线（命令用 {@code EntityArgument.player()}），所以走 {@code ServerPlayer}
     *       重载，上游会把「已装备」同步给客户端；</li>
     *   <li>解锁后立刻装备——测试时要的就是「给完马上在手里看到」，不用再翻皮肤柜。</li>
     * </ul>
     * 幂等：已解锁不重复解锁，已装备不重复装备；两者都成立时 {@code changed=false}。
     */
    public static GrantResult grantAndEquip(ServerPlayer target, String type, String skin)
            throws WebException {
        String canonical = TradeService.canonicalType(type);
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonical)) {
            throw new WebException("E_VALIDATION", "未知的武器种类：" + type);
        }
        TradeService.requireSkinName(skin);
        if (!HabiSkinPlayerApi.isRegistered(canonical, skin)) {
            throw new WebException("E_VALIDATION", "皮肤未在游戏服务器注册：" + canonical + ":" + skin);
        }
        boolean unlocked = HabiSkinPlayerApi.isUnlocked(target.getUUID(), canonical, skin);
        boolean equipped = skin.equals(HabiSkinPlayerApi.equipped(target.getUUID(), canonical));
        if (!unlocked) {
            HabiAssets.require(HabiSkinPlayerApi.unlock(target, canonical, skin), "皮肤发放失败");
        }
        if (!equipped) {
            HabiAssets.require(HabiSkinPlayerApi.equip(target, canonical, skin), "皮肤装备失败");
        }
        NpcAiLog.LOGGER.info("[皮肤命令] {} ← {}:{}（新解锁={}，重新装备={}）",
                target.getGameProfile().getName(), canonical, skin, !unlocked, !equipped);
        return new GrantResult(canonical, skin, !unlocked, !equipped);
    }

    /** {@link #grantAndEquip} 的结果（给命令拼回显用）。 */
    public record GrantResult(String type, String skin, boolean newlyUnlocked, boolean newlyEquipped) {}

    private static JsonObject result(boolean granted, boolean already, String targetGameId,
            String canonical, String skin) {
        JsonObject r = new JsonObject();
        r.addProperty("granted", granted);
        r.addProperty("already", already);
        r.addProperty("targetGameId", targetGameId);
        r.addProperty("type", canonical);
        r.addProperty("skin", skin);
        return r;
    }

    private static String str(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : "";
    }
}
