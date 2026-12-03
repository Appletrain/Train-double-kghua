package com.kghua.npcai.service;

import com.google.gson.JsonObject;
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
 * 皮肤赠送服务（3.2.5 / W6 视频直播板块「送礼」，10-08）：
 * 把送礼人 fromGameId 的某皮肤 quantity 份单向转移给收礼人 toGameId —— <b>只搬皮肤，不碰任何货币</b>。
 *
 * <p>与交易（{@link TradeService#buy}）的区别：没有挂牌/价格/95% 分成，是纯赠与；
 * 与 {@link CardTradeService} 同款的「幂等 settleId + 全量预检 + 先到手后脱手 + 失败反向回滚」骨架。
 *
 * <p>args: {settleId, fromGameId, toGameId, type, skin, quantity?}
 * <ul>
 *   <li>settleId（≤128）幂等：网站超时重试/重放，重复请求返回 duplicate:true 不再执行；</li>
 *   <li>quantity 1~999（网站按 hello caps 的 skin.gift 门控；无份数环境只放行 1）；</li>
 *   <li>顺序同交易：收礼人先到手（已拥有 → 份数 +quantity；未有 → unlock，quantity&gt;1 再 set），
 *       送礼人再脱手（份数 -quantity，归零才卸装 + lock）；送礼人侧失败 → 回滚收礼人侧；</li>
 *   <li>自己送自己拒绝（E_VALIDATION）。</li>
 * </ul>
 */
public final class SkinGiftService {

    /** 已处理 settleId 的 LRU（与 CardTradeService/TradeService 同款；≤5000 内存有界） */
    private static final Map<String, Boolean> SEEN = new LinkedHashMap<>(5000, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 5000;
        }
    };

    private SkinGiftService() {}

    public static JsonObject gift(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = args.has("settleId") && !args.get("settleId").isJsonNull()
            ? args.get("settleId").getAsString() : "";
        if (settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少 settleId");
        }
        String fromGameId = str(args, "fromGameId");
        String toGameId = str(args, "toGameId");
        if (fromGameId.isBlank() || fromGameId.length() > 32) {
            throw new WebException("E_VALIDATION", "送礼人无效");
        }
        if (toGameId.isBlank() || toGameId.length() > 32) {
            throw new WebException("E_VALIDATION", "收礼人无效");
        }
        if (fromGameId.equalsIgnoreCase(toGameId)) {
            throw new WebException("E_VALIDATION", "不能给自己送礼物");
        }
        String type = str(args, "type");
        String skin = str(args, "skin");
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
            NpcAiMod.LOGGER.info("[皮肤赠送] settleId 重复（已执行过，直接返回）：{}", settleId);
            return duplicateResult(quantity);
        }

        UUID fromUuid = OfflineUuid.of(fromGameId);
        UUID toUuid = OfflineUuid.of(toGameId);
        Plan plan = preflight(canonical, skin, fromUuid, toUuid, quantity);
        JsonObject r = transfer(server, fromGameId, toGameId, fromUuid, toUuid, canonical, skin, plan);

        synchronized (SEEN) {
            SEEN.put(settleId, Boolean.TRUE);
        }
        return r;
    }

    /** 一次赠送的转移计划：copyMode=true 走份数语义；giverCopies/quantity 仅在 copyMode 下有意义 */
    private record Plan(boolean copyMode, int giverCopies, int quantity) {}

    /**
     * 前置校验（送礼人有效份数 + 收礼人状态），口径与 {@link TradeService} 的交易预检一致：
     * 送礼人有效份数 = 已解锁 ? max(1, 份数) : 0；份数读取失败（-1）→ 本单回退旧语义；
     * 无份数环境：quantity 只能 1，且收礼人已拥有则拒绝（旧语义下重复赠送没有意义）。
     */
    private static Plan preflight(String canonical, String skin, UUID fromUuid, UUID toUuid, int quantity)
            throws WebException {
        boolean giverUnlocked = HabiSkinPlayerApi.isUnlocked(fromUuid, canonical, skin);
        boolean receiverAlready = HabiSkinPlayerApi.isUnlocked(toUuid, canonical, skin);
        boolean copyMode = SkinCopies.available();
        int giverCopies = -1;
        if (copyMode) {
            int cnt = SkinCopies.count(fromUuid, canonical, skin);
            if (cnt < 0) {
                copyMode = false; // 份数读取失败 → 本单回退旧语义
            } else {
                giverCopies = giverUnlocked ? Math.max(1, cnt) : 0;
            }
        }

        if (copyMode) {
            if (giverCopies < quantity) {
                throw new WebException("E_NOT_FOUND", quantity > 1
                    ? "您的皮肤份数不足（剩 " + giverCopies + " 份）"
                    : "您没有该皮肤");
            }
        } else {
            if (quantity > 1) {
                throw new WebException("E_UNSUPPORTED", "当前服务器不支持多份赠送");
            }
            if (!giverUnlocked) {
                throw new WebException("E_NOT_FOUND", "您没有该皮肤");
            }
            if (receiverAlready) {
                throw new WebException("E_ALREADY_OWNED", "对方已拥有该皮肤！");
            }
        }
        return new Plan(copyMode, giverCopies, quantity);
    }

    /** 转移核心（顺序同交易：收礼人先到手，送礼人再脱手；送礼人侧失败 → 回滚收礼人侧） */
    private static JsonObject transfer(MinecraftServer server, String fromGameId, String toGameId,
            UUID fromUuid, UUID toUuid, String canonical, String skin, Plan plan) throws WebException {
        boolean receiverAlready = HabiSkinPlayerApi.isUnlocked(toUuid, canonical, skin);

        // ---- 1) 收礼人先到手 ----
        if (receiverAlready && !plan.copyMode()) {
            throw new WebException("E_ALREADY_OWNED", "对方已拥有该皮肤！"); // 旧语义防御（preflight 已拦，正常不可达）
        }
        if (receiverAlready) {
            if (!SkinCopies.add(toUuid, canonical, skin, plan.quantity())) {
                throw new WebException("E_INTERNAL", "皮肤份数增加失败");
            }
        } else {
            HabiAssets.require(HabiSkinPlayerApi.unlock(toUuid, canonical, skin), "皮肤解锁失败");
            // 多份：unlock 只播种 1 份，补 set 成 quantity（含份数残留的收礼人——set 覆盖而非叠加）
            if (plan.quantity() > 1 && !SkinCopies.set(toUuid, canonical, skin, plan.quantity())) {
                // set 失败已内部回滚；再把刚解锁的收礼人锁回去——赠送未成立，绝不留下「白得 1 份」
                try {
                    HabiAssets.require(HabiSkinPlayerApi.lock(toUuid, canonical, skin), "皮肤回滚失败");
                } catch (Throwable t) {
                    NpcAiMod.LOGGER.error("[皮肤赠送] 收礼人解锁回滚失败（需人工核对）：{} {}:{}", toUuid, canonical, skin, t);
                }
                throw new WebException("E_INTERNAL", "皮肤份数设置失败");
            }
        }

        // ---- 2) 送礼人脱手（失败 → 回滚收礼人） ----
        int remaining;
        try {
            remaining = releaseGiver(fromUuid, canonical, skin, plan);
        } catch (Throwable t) {
            undoReceiver(toUuid, receiverAlready, canonical, skin, plan);
            if (t instanceof WebException we) throw we;
            throw new WebException("E_INTERNAL", "皮肤转移失败");
        }

        // 双方在线提示（离线由网站礼物动态列表展示，无需邮件）
        String tag = canonical + ":" + skin + (plan.quantity() > 1 ? " ×" + plan.quantity() + " 份" : "");
        ServerPlayer sender = server.getPlayerList().getPlayerByName(fromGameId);
        if (sender != null) {
            sender.sendSystemMessage(Component.literal("§a已送出礼物：" + tag + " → " + toGameId));
        }
        ServerPlayer receiver = server.getPlayerList().getPlayerByName(toGameId);
        if (receiver != null) {
            receiver.sendSystemMessage(Component.literal("§a收到 " + fromGameId + " 送来的礼物：" + tag + "！"));
        }

        JsonObject r = new JsonObject();
        r.addProperty("applied", true);
        r.addProperty("duplicate", false);
        r.addProperty("remaining", remaining);
        r.addProperty("quantity", plan.quantity());
        r.addProperty("copyMode", plan.copyMode());
        return r;
    }

    /**
     * 送礼人脱手：份数 -quantity；还有剩 → 只降份数（不 lock、不卸装）；
     * 归零 → 卸装 + lock + 清份数（顺序刻意「先 lock 后清份数」，中途崩溃只留死数据）。
     * @return 送礼人剩余份数（旧语义恒 0）
     */
    private static int releaseGiver(UUID fromUuid, String canonical, String skin, Plan plan) throws WebException {
        if (!plan.copyMode()) {
            if (skin.equals(HabiSkinPlayerApi.equipped(fromUuid, canonical))) {
                HabiAssets.require(HabiSkinPlayerApi.equip(fromUuid, canonical, "default"), "皮肤卸下失败");
            }
            HabiAssets.require(HabiSkinPlayerApi.lock(fromUuid, canonical, skin), "皮肤移除失败");
            return 0;
        }

        int remaining = Math.max(0, plan.giverCopies() - plan.quantity());
        if (remaining > 0) {
            if (!SkinCopies.set(fromUuid, canonical, skin, remaining)) {
                throw new WebException("E_INTERNAL", "皮肤份数更新失败");
            }
            return remaining;
        }

        if (skin.equals(HabiSkinPlayerApi.equipped(fromUuid, canonical))) {
            HabiAssets.require(HabiSkinPlayerApi.equip(fromUuid, canonical, "default"), "皮肤卸下失败");
        }
        HabiAssets.require(HabiSkinPlayerApi.lock(fromUuid, canonical, skin), "皮肤移除失败");
        if (!SkinCopies.set(fromUuid, canonical, skin, 0)) {
            // 只影响账本整洁（unlocked 已为 false，preflight 不会再放行）；不因它毁掉已完成的赠送
            NpcAiMod.LOGGER.warn("[皮肤赠送] 送礼人份数清零失败（不影响赠送）：{} {}:{}", fromUuid, canonical, skin);
        }
        return 0;
    }

    /** 送礼人脱手失败 → 回滚收礼人侧到手操作（尽力而为；失败只记日志） */
    private static void undoReceiver(UUID toUuid, boolean receiverAlready, String canonical, String skin, Plan plan) {
        try {
            if (receiverAlready) {
                if (!SkinCopies.add(toUuid, canonical, skin, -plan.quantity())) {
                    NpcAiMod.LOGGER.error("[皮肤赠送] 收礼人份数回滚失败：{} {}:{}", toUuid, canonical, skin);
                }
            } else {
                // 刚解锁的收礼人：锁回去。unlock 播种的份数留着无碍（未解锁 → 有效份数 0）
                HabiAssets.require(HabiSkinPlayerApi.lock(toUuid, canonical, skin), "皮肤回滚失败");
            }
        } catch (Throwable t) {
            NpcAiMod.LOGGER.error("[皮肤赠送] 收礼人回滚失败（需人工核对）：{} {}:{}", toUuid, canonical, skin, t);
        }
    }

    /** settleId 是否已处理过（空 settleId 恒 false） */
    private static boolean hasSeen(String settleId) {
        if (settleId == null || settleId.isBlank()) return false;
        synchronized (SEEN) {
            return SEEN.containsKey(settleId);
        }
    }

    /** 重复请求的统一回执（applied=false：网站重放遇到它按「已执行」处理） */
    private static JsonObject duplicateResult(int quantity) {
        JsonObject r = new JsonObject();
        r.addProperty("applied", false);
        r.addProperty("duplicate", true);
        r.addProperty("remaining", -1);
        r.addProperty("quantity", quantity);
        r.addProperty("copyMode", false);
        return r;
    }

    private static String str(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : "";
    }
}
