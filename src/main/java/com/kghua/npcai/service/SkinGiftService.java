package com.kghua.npcai.service;

import com.cowboymod.kcard.KcardOwnershipCache;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Single-direction skin transfer; currency is exclusively owned by the website. */
public final class SkinGiftService {
    private static final String LEDGER_OP = "skin.gift";
    private SkinGiftService() {}

    public static JsonObject gift(MinecraftServer server, JsonObject args) throws WebException {
        String settleId = str(args, "settleId");
        SettlementLedger.requireSettleId(settleId);
        String fromGameId = str(args, "fromGameId");
        String toGameId = str(args, "toGameId");
        if (fromGameId.isBlank() || fromGameId.length() > 32 || toGameId.isBlank() || toGameId.length() > 32) {
            throw new WebException("E_VALIDATION", "玩家无效");
        }
        if (fromGameId.equalsIgnoreCase(toGameId)) throw new WebException("E_VALIDATION", "不能给自己送礼物");
        String canonical = TradeService.canonicalType(str(args, "type"));
        String skin = str(args, "skin");
        if (!SkinDefinition.SUPPORTED_TYPES.contains(canonical)) throw new WebException("E_VALIDATION", "未知的武器种类");
        TradeService.requireSkinName(skin);
        int quantity;
        try {
            quantity = SettlementArguments.integer(args, "quantity", 1);
        } catch (Exception failure) {
            throw new WebException("E_VALIDATION", "数量不合法");
        }
        TradeService.requireQuantity(quantity);
        UUID fromUuid = OfflineUuid.of(fromGameId);
        UUID toUuid = OfflineUuid.of(toGameId);
        SettlementLedger.Transaction tx = SettlementLedger.start(LEDGER_OP, settleId,
            "gift|" + fromUuid + "|" + toUuid + "|" + canonical + "|" + skin + "|" + quantity);
        if (tx.duplicate()) return duplicateResult(quantity);
        return tx.execute(() -> {
            HabiAssets.requireReady();
            TransferPlan plan = plan(fromUuid, toUuid, canonical, skin, quantity);
            JsonObject result = transferSkins(fromUuid, toUuid, canonical, skin, plan, tx);
            tx.commit("remaining=" + result.get("remaining").getAsInt());
            tx.afterCommit("invalidate.sender", () -> KcardOwnershipCache.invalidate(fromUuid));
            tx.afterCommit("invalidate.receiver", () -> KcardOwnershipCache.invalidate(toUuid));
            String tag = canonical + ":" + skin + (quantity > 1 ? " ×" + quantity + " 份" : "");
            tx.afterCommit("notice.sender", () -> {
                ServerPlayer sender = server == null ? null : server.getPlayerList().getPlayerByName(fromGameId);
                if (sender != null) sender.sendSystemMessage(Component.literal("§a已送出礼物：" + tag + " → " + toGameId));
            });
            tx.afterCommit("notice.receiver", () -> {
                ServerPlayer receiver = server == null ? null : server.getPlayerList().getPlayerByName(toGameId);
                if (receiver != null) receiver.sendSystemMessage(Component.literal("§a收到 " + fromGameId + " 送来的礼物：" + tag));
            });
            return result;
        });
    }

    record TransferPlan(boolean copyMode, int giverCopies, boolean receiverAlready, int receiverCopies,
                        String giverEquipped, int quantity) {}

    /** Shared with trade.buy: preflight reads only, with both sides captured for reconciliation. */
    static TransferPlan plan(UUID from, UUID to, String canonical, String skin, int quantity) throws WebException {
        if (from.equals(to)) throw new WebException("E_VALIDATION", "不能转移给自己");
        boolean giverUnlocked = HabiSkinPlayerApi.isUnlocked(from, canonical, skin);
        boolean receiverAlready = HabiSkinPlayerApi.isUnlocked(to, canonical, skin);
        boolean copyMode = SkinCopies.available();
        int giverCopies = -1;
        int receiverCopies = -1;
        if (copyMode) {
            int giverCount = SkinCopies.count(from, canonical, skin);
            int receiverCount = SkinCopies.count(to, canonical, skin);
            if (giverCount < 0 || receiverCount < 0) {
                throw new WebException("E_INTERNAL", "皮肤份数读取失败，拒绝降级转移");
            }
            giverCopies = giverUnlocked ? Math.max(1, giverCount) : 0;
            receiverCopies = receiverAlready ? Math.max(1, receiverCount) : 0;
            if (giverCopies < quantity) throw new WebException("E_NOT_FOUND", "皮肤份数不足（剩 " + giverCopies + " 份）");
            if (receiverCopies > Integer.MAX_VALUE - quantity) throw new WebException("E_VALIDATION", "收件人份数超限");
        } else {
            if (quantity > 1) throw new WebException("E_UNSUPPORTED", "当前服务器不支持多份转移");
            if (!giverUnlocked) throw new WebException("E_NOT_FOUND", "您没有该皮肤");
            if (receiverAlready) throw new WebException("E_ALREADY_OWNED", "对方已拥有该皮肤");
        }
        return new TransferPlan(copyMode, giverCopies, receiverAlready, receiverCopies,
            HabiSkinPlayerApi.equipped(from, canonical), quantity);
    }

    /**
     * No inverse +/- guessing on failure: the failing API may already have persisted a write.
     * Undoing only the receiver cannot prove the giver was restored. Preserve both sides for review.
     */
    interface SkinWrites {
        void unlock(UUID player, String type, String skin) throws Exception;
        void equipDefault(UUID player, String type) throws Exception;
        void lock(UUID player, String type, String skin) throws Exception;
        void setCopies(UUID player, String type, String skin, int count) throws Exception;
    }

    static final SkinWrites WRITES = new SkinWrites() {
        public void unlock(UUID player, String type, String skin) throws WebException {
            HabiAssets.require(HabiSkinPlayerApi.unlock(player, type, skin), "皮肤解锁失败");
        }
        public void equipDefault(UUID player, String type) throws WebException {
            HabiAssets.require(HabiSkinPlayerApi.equip(player, type, "default"), "皮肤卸下失败");
        }
        public void lock(UUID player, String type, String skin) throws WebException {
            HabiAssets.require(HabiSkinPlayerApi.lock(player, type, skin), "皮肤移除失败");
        }
        public void setCopies(UUID player, String type, String skin, int count) throws WebException {
            if (!SkinCopies.set(player, type, skin, count)) throw new WebException("E_INTERNAL", "皮肤份数更新失败");
        }
    };

    static JsonObject transferSkins(UUID from, UUID to, String canonical, String skin, TransferPlan plan,
            SettlementLedger.Transaction tx) throws Exception {
        return transferSkins(from, to, canonical, skin, plan, tx, WRITES);
    }

    static JsonObject transferSkins(UUID from, UUID to, String canonical, String skin, TransferPlan plan,
            SettlementLedger.Transaction tx, SkinWrites writes) throws Exception {
        tx.checkpoint("plan:copyMode=" + plan.copyMode() + ";giverCopies=" + plan.giverCopies()
            + ";receiverAlready=" + plan.receiverAlready() + ";receiverCopies=" + plan.receiverCopies()
            + ";giverEquipped=" + plan.giverEquipped());
        if (!plan.receiverAlready()) {
            tx.mutate("receiver.unlock", () -> { writes.unlock(to, canonical, skin); return null; });
        }
        if (plan.copyMode()) {
            setCopies(tx, "receiver", to, canonical, skin, plan.receiverCopies() + plan.quantity(), writes);
        }
        int remaining = plan.copyMode() ? plan.giverCopies() - plan.quantity() : 0;
        if (remaining > 0) {
            setCopies(tx, "giver", from, canonical, skin, remaining, writes);
        } else {
            if (skin.equals(plan.giverEquipped())) {
                tx.mutate("giver.unequip", () -> { writes.equipDefault(from, canonical); return null; });
            }
            tx.mutate("giver.lock", () -> { writes.lock(from, canonical, skin); return null; });
            if (plan.copyMode()) setCopies(tx, "giver", from, canonical, skin, 0, writes);
        }
        JsonObject result = new JsonObject();
        result.addProperty("applied", true);
        result.addProperty("duplicate", false);
        result.addProperty("remaining", remaining);
        result.addProperty("quantity", plan.quantity());
        result.addProperty("copyMode", plan.copyMode());
        return result;
    }

    private static void setCopies(SettlementLedger.Transaction tx, String side, UUID uuid, String type,
            String skin, int count, SkinWrites writes) throws Exception {
        tx.mutate(side + ".copies=" + count, () -> {
            writes.setCopies(uuid, type, skin, count);
            return null;
        });
    }

    private static JsonObject duplicateResult(int quantity) {
        JsonObject result = new JsonObject();
        result.addProperty("applied", false);
        result.addProperty("duplicate", true);
        result.addProperty("remaining", -1);
        result.addProperty("quantity", quantity);
        result.addProperty("copyMode", false);
        return result;
    }

    private static String str(JsonObject args, String key) {
        return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : "";
    }
}
