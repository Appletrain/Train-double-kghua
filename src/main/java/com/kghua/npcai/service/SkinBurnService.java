package com.kghua.npcai.service;

import com.cowboymod.kcard.KcardOwnershipCache;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;

import java.util.UUID;

/**
 * 皮肤「官方回收」销毁命令（3.4.99，11-16 网站交易板块「官方回收」）：
 * {@code skin.burn} = 把玩家 gameId 名下的某皮肤 quantity 份**从存档移除**（不转给任何人）。
 */
public final class SkinBurnService {

    private static final String LEDGER_OP = "skin.burn";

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
            quantity = SettlementArguments.integer(args, "quantity", 1);
        } catch (Exception e) {
            throw new WebException("E_VALIDATION", "数量不合法");
        }
        String canonical = TradeService.canonicalType(type);
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonical)) {
            throw new WebException("E_VALIDATION", "未知的武器种类");
        }
        TradeService.requireSkinName(skin);
        TradeService.requireQuantity(quantity);

        UUID uuid = OfflineUuid.of(gameId);
        SettlementLedger.Transaction tx = SettlementLedger.start(LEDGER_OP, settleId,
            "burn|" + uuid + "|" + canonical + "|" + skin + "|" + quantity);
        if (tx.duplicate()) return duplicateResult(quantity);
        return tx.execute(() -> {
            HabiAssets.requireReady();
            Plan plan = preflight(canonical, skin, uuid, quantity);
            tx.checkpoint("plan:copyMode=" + plan.copyMode() + ";copies=" + plan.copies());
            int remaining = release(uuid, canonical, skin, plan, tx);
            tx.commit("remaining=" + remaining);
            tx.afterCommit("invalidate", () -> KcardOwnershipCache.invalidate(uuid));
            tx.afterCommit("notice", () -> {
                ServerPlayer online = server == null ? null : server.getPlayerList().getPlayerByName(gameId);
                if (online != null) {
                    online.sendSystemMessage(Component.literal("§d官方已回收你的皮肤：" + canonical + ":" + skin
                        + (plan.quantity() > 1 ? " ×" + plan.quantity() + " 份" : "")));
                }
            });
            JsonObject r = new JsonObject();
            r.addProperty("applied", true);
            r.addProperty("duplicate", false);
            r.addProperty("remaining", remaining);
            r.addProperty("quantity", plan.quantity());
            r.addProperty("copyMode", plan.copyMode());
            return r;
        });
    }

    static record Plan(boolean copyMode, int copies, int quantity) {}

    /** 前置校验：有效份数 = 已解锁 ? max(1, 份数) : 0；口径与 SkinGiftService/TradeService 一致。 */
    private static Plan preflight(String canonical, String skin, UUID uuid, int quantity) throws WebException {
        boolean unlocked = HabiSkinPlayerApi.isUnlocked(uuid, canonical, skin);
        boolean copyMode = SkinCopies.available();
        int copies = -1;
        if (copyMode) {
            int cnt = SkinCopies.count(uuid, canonical, skin);
            if (cnt < 0) {
                throw new WebException("E_INTERNAL", "皮肤份数读取失败，拒绝降级回收");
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
     * 销毁核心（同转移的 giver 侧，逐步持久化意图）：
     * 还有剩 → 只降份数（不 lock、不卸装）；归零 → 卸装 + lock + 清份数。
     * @return 销毁后剩余份数（旧语义恒 0）
     */
    private static int release(UUID uuid, String canonical, String skin, Plan plan,
            SettlementLedger.Transaction tx) throws Exception {
        return release(uuid, canonical, skin, plan, tx, SkinGiftService.WRITES,
            skin.equals(HabiSkinPlayerApi.equipped(uuid, canonical)));
    }

    static int release(UUID uuid, String canonical, String skin, Plan plan,
            SettlementLedger.Transaction tx, SkinGiftService.SkinWrites writes, boolean equipped) throws Exception {
        if (plan.copyMode() && plan.copies() > plan.quantity()) {
            int remaining = plan.copies() - plan.quantity();
            tx.mutate("owner.copies=" + remaining, () -> {
                writes.setCopies(uuid, canonical, skin, remaining);
                return null;
            });
            return remaining;
        }
        if (equipped) {
            tx.mutate("owner.unequip", () -> { writes.equipDefault(uuid, canonical); return null; });
        }
        tx.mutate("owner.lock", () -> { writes.lock(uuid, canonical, skin); return null; });
        if (plan.copyMode()) {
            tx.mutate("owner.copies=0", () -> {
                writes.setCopies(uuid, canonical, skin, 0);
                return null;
            });
        }
        return 0;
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
