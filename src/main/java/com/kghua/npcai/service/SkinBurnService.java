package com.kghua.npcai.service;

import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 皮肤「官方回收」销毁命令（3.4.99，11-16 网站交易板块「官方回收」）：
 * {@code skin.burn} = 把玩家 gameId 名下的某皮肤 quantity 份**从存档移除**（不转给任何人）。
 *
 * <p>这是真正的销毁：不像 {@link SkinGiftService} 有收礼人，回收后皮肤只存在于网站流水里
 * （K币由网站侧账本结算，mod 不碰任何货币）。语义与 {@link SkinGiftService} 的「送礼人脱手」
 * 完全一致：份数 -quantity；还有剩只降份数，归零才卸装 + lock + 清份数。
 *
 * <p>安全口径：
 * <ul>
 *   <li>settleId（≤128）幂等：网站超时重试/恢复扫描用同一 settleId 重放，重复请求返回
 *       {@code duplicate:true} 不再扣第二份；LRU 有界（5000）；</li>
 *   <li>全量预检在写之前：份数不足/未解锁直接 E_NOT_FOUND，不做任何写；</li>
 *   <li>无份数能力（旧 habitrain）→ quantity 只能 1，按旧语义整条 lock；</li>
 *   <li>与交易/赠送一致：不校验「网站正在挂牌/出租」，那由网站侧 freeCopies 守卫先行拦截，
 *       本侧只保证不把玩家没有的份数扣成负数。</li>
 * </ul>
 *
 * <p>args: {@code {settleId, gameId, type, skin, quantity?}}；返回
 * {@code {applied, duplicate, remaining, quantity, copyMode}}。
 */
public final class SkinBurnService {

    /** 已处理 settleId 的 LRU（与 SkinGiftService/TradeService 同款；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private SkinBurnService() {}

    public static JsonObject burn(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = args.has("settleId") && !args.get("settleId").isJsonNull()
            ? args.get("settleId").getAsString() : "";
        if (settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少 settleId");
        }
        String gameId = args.has("gameId") && !args.get("gameId").isJsonNull()
            ? args.get("gameId").getAsString() : "";
        if (gameId.isBlank() || gameId.length() > 32) {
            throw new WebException("E_VALIDATION", "玩家无效");
        }
        String type = args.has("type") && !args.get("type").isJsonNull() ? args.get("type").getAsString() : "";
        String skin = args.has("skin") && !args.get("skin").isJsonNull() ? args.get("skin").getAsString() : "";
        int quantity;
        try {
            quantity = args.has("quantity") ? args.get("quantity").getAsInt() : 1;
        } catch (Exception e) {
            throw new WebException("E_VALIDATION", "数量不合法");
        }
        String canonical = TradeService.canonicalType(type);
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonical)) {
            throw new WebException("E_VALIDATION", "未知的武器种类");
        }
        TradeService.requireSkinName(skin);
        TradeService.requireQuantity(quantity);

        if (hasSeen(settleId)) {
            NpcAiMod.LOGGER.info("[皮肤回收] settleId 重复（已执行过，直接返回）：{}", settleId);
            return duplicateResult(quantity);
        }

        UUID uuid = OfflineUuid.of(gameId);
        Plan plan = preflight(canonical, skin, uuid, quantity);
        int remaining = release(uuid, canonical, skin, plan);

        synchronized (SEEN) {
            SEEN.put(settleId, Boolean.TRUE);
        }

        // 在线玩家给一句反馈（网站侧还有 toast；这里只是游戏内可见）
        ServerPlayer online = server.getPlayerList().getPlayerByName(gameId);
        if (online != null) {
            online.sendSystemMessage(Component.literal("§d官方已回收你的皮肤：" + canonical + ":" + skin
                + (plan.quantity() > 1 ? " ×" + plan.quantity() + " 份" : "") + "，K币已到账"));
        }

        JsonObject r = new JsonObject();
        r.addProperty("applied", true);
        r.addProperty("duplicate", false);
        r.addProperty("remaining", remaining);
        r.addProperty("quantity", plan.quantity());
        r.addProperty("copyMode", plan.copyMode());
        return r;
    }

    private record Plan(boolean copyMode, int copies, int quantity) {}

    /** 前置校验：有效份数 = 已解锁 ? max(1, 份数) : 0；口径与 SkinGiftService/TradeService 一致。 */
    private static Plan preflight(String canonical, String skin, UUID uuid, int quantity) throws WebException {
        boolean unlocked = HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin);
        boolean copyMode = SkinCopies.available();
        int copies = -1;
        if (copyMode) {
            int cnt = SkinCopies.count(uuid, canonical, skin);
            if (cnt < 0) {
                copyMode = false; // 份数读取失败 → 本单回退旧语义
            } else {
                copies = unlocked ? Math.max(1, cnt) : 0;
            }
        }
        if (copyMode) {
            if (copies < quantity) {
                throw new WebException("E_NOT_FOUND", quantity > 1
                    ? "你的皮肤份数不足（剩 " + copies + " 份）"
                    : "你没有该皮肤");
            }
        } else {
            if (quantity > 1) {
                throw new WebException("E_UNSUPPORTED", "当前服务器不支持多份回收");
            }
            if (!unlocked) {
                throw new WebException("E_NOT_FOUND", "你没有该皮肤");
            }
        }
        return new Plan(copyMode, copies, quantity);
    }

    /**
     * 销毁核心（与 {@link SkinGiftService} 的 releaseGiver 逐行同口径）：
     * 还有剩 → 只降份数（不 lock、不卸装）；归零 → 卸装 + lock + 清份数。
     * @return 销毁后剩余份数（旧语义恒 0）
     */
    private static int release(UUID uuid, String canonical, String skin, Plan plan) throws WebException {
        if (!plan.copyMode()) {
            if (skin.equals(HabiSkinPlayerApi.equipped(uuid, canonical))) {
                HabiAssets.require(HabiSkinPlayerApi.equip(uuid, canonical, "default"), "皮肤卸下失败");
            }
            HabiAssets.require(HabiSkinPlayerApi.lock(uuid, canonical, skin), "皮肤移除失败");
            return 0;
        }

        int remaining = Math.max(0, plan.copies() - plan.quantity());
        if (remaining > 0) {
            if (!SkinCopies.set(uuid, canonical, skin, remaining)) {
                throw new WebException("E_INTERNAL", "皮肤份数更新失败");
            }
            return remaining;
        }

        if (skin.equals(HabiSkinPlayerApi.equipped(uuid, canonical))) {
            HabiAssets.require(HabiSkinPlayerApi.equip(uuid, canonical, "default"), "皮肤卸下失败");
        }
        HabiAssets.require(HabiSkinPlayerApi.lock(uuid, canonical, skin), "皮肤移除失败");
        if (!SkinCopies.set(uuid, canonical, skin, 0)) {
            // 只影响账本整洁（unlocked 已为 false）；不因它把已完成的回收判失败
            NpcAiMod.LOGGER.warn("[皮肤回收] 份数清零失败（不影响回收）：{} {}:{}", uuid, canonical, skin);
        }
        return 0;
    }

    private static boolean hasSeen(String settleId) {
        if (settleId == null || settleId.isBlank()) return false;
        synchronized (SEEN) {
            return SEEN.containsKey(settleId);
        }
    }

    private static JsonObject duplicateResult(int quantity) {
        JsonObject r = new JsonObject();
        r.addProperty("applied", false);
        r.addProperty("duplicate", true);
        r.addProperty("remaining", -1);
        r.addProperty("quantity", quantity);
        r.addProperty("copyMode", false);
        return r;
    }
}
