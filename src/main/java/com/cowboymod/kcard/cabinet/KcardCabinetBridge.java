package com.cowboymod.kcard.cabinet;

import com.cowboymod.kcard.KcardOwnershipCache;
import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.network.KcardCabinetActionC2S;
import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.kghua.npcai.block.KcardDisplayCabinetBlock;
import com.kghua.npcai.block.KcardDisplayCabinetBlockEntity;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * K卡展示柜动作入口（11-11 用户需求 4 改版：<b>免费 24 小时展示 + 12 小时冷却</b>）。
 *
 * <p>旧版（10-06）走「上行网站租位/放卡 → 网站扣 K币 → 下行 state」——展示位是付费租约。
 * 本版把展示状态权威收回 mod：
 * <ul>
 *   <li>{@code DISPLAY}（variant 非空）= 首次放卡 / 换卡：<b>不产生任何 K币流水</b>，
 *       直接写 BE 六槽并广播；首次放卡从此刻起 24 小时，换卡只改卡片字段、沿用原到期时刻；</li>
 *   <li>{@code DISPLAY}（variant 为空）= 取下：槽位立刻空出，并立刻进入 12 小时冷却；</li>
 *   <li>{@code RENT} 已废弃：旧客户端发来只回一句「改为免费」，绝不转发给网站（不再扣款）。</li>
 * </ul>
 *
 * <p>防线（改包一律不信客户端）：目标必须是展示柜、距离 ≤64 格、400ms 限速、槽位 0..5；
 * 放卡还必须通过网站持有缓存（{@link KcardOwnershipCache}）校验，且每个玩家同一时间只能有一个展示位。
 * 冷却/展示计时存 {@link KcardCabinetDisplayRules}（离线也准）。
 */
public final class KcardCabinetBridge {

    private KcardCabinetBridge() {}

    private static final int SLOTS = KcardCabinetStateS2C.SLOTS;

    /** 服务端校验距离上限（格²；与打广告/展示场景对齐，防远程改包操作别人家的柜子）。 */
    private static final double MAX_DIST_SQ = 64.0 * 64.0;

    /** 轻量限速（与召唤服务同口径：同一玩家 400ms 内只处理一个柜子动作，防连点刷包）。 */
    private static final long ACTION_MIN_MS = 400;
    private static final Map<UUID, Long> LAST_ACTION_MS = new ConcurrentHashMap<>();

    private static final String[] SLOT_NAMES =
        {"上层左侧", "上层中间", "上层右侧", "下层左侧", "下层中间", "下层右侧"};

    /** C2S 入口（已切回主线程；客户端改包防线全在这里）。 */
    public static void handleAction(ServerPlayer player, KcardCabinetActionC2S p) {
        long now = System.currentTimeMillis();
        Long last = LAST_ACTION_MS.get(player.getUUID());
        if (last != null && now - last < ACTION_MIN_MS) return;
        LAST_ACTION_MS.put(player.getUUID(), now);
        try {
            if (p.pos() == 0L) return;   // 改包：无位置上下文
            BlockPos bp = BlockPos.of(p.pos());
            if (!(player.level().getBlockState(bp).getBlock() instanceof KcardDisplayCabinetBlock)) {
                return;   // 改包：目标不是展示柜（拆了/换成别的方块）
            }
            if (player.distanceToSqr(bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5) > MAX_DIST_SQ) {
                return;   // 改包：距离过远
            }
            switch (p.action()) {
                case KcardCabinetActionC2S.RENT -> player.displayClientMessage(Component.literal(
                    "§e展示位已改为免费放置（展示 24 小时 / 冷却 12 小时），请重开柜子"), false);
                case KcardCabinetActionC2S.DISPLAY -> {
                    if (p.slot() < 0 || p.slot() >= SLOTS) return;
                    String key = p.variantKey() == null ? "" : p.variantKey();
                    KcardVariant v = key.isEmpty() ? null : KcardVariant.fromKey(key);
                    if (!key.isEmpty() && v == null) {
                        player.displayClientMessage(Component.literal("§c无效的K卡数据，请重开面板后重试"), false);
                        return;
                    }
                    display(player, bp, p.slot(), v);
                }
                default -> { /* 未知动作静默忽略（旧客户端/改包） */ }
            }
        } catch (Throwable t) {
            // 服务端交互兜底：不允许任何异常冒泡打断主线程
            player.displayClientMessage(Component.literal("§c展示柜操作失败，请稍后重试"), false);
        }
    }

    /**
     * 放卡 / 换卡 / 取下（本地权威，不产生 K币流水）。
     *
     * @param v null = 取下；非 null = 放卡或换卡
     */
    private static void display(ServerPlayer player, BlockPos bp, int slot, KcardVariant v) {
        if (!(player.level().getBlockEntity(bp) instanceof KcardDisplayCabinetBlockEntity cab)) {
            player.displayClientMessage(Component.literal("§c展示柜数据异常，请重开面板后重试"), false);
            return;
        }
        long now = System.currentTimeMillis();
        String me = player.getGameProfile().getName();

        KcardDisplayCabinetBlockEntity.Slot cur = cab.slot(slot);
        if (cur != null && (now >= cur.expiresAt() || cur.cardId() == null || cur.cardId().isEmpty())) {
            // 惰性清掉已过期/半截数据（BE ticker 每 20t 也会清，这是交互时刻的即时兜底）
            cab.setSlotAndSync(slot, null);
            cur = null;
        }

        if (v == null) {
            // —— 取下：槽位立刻空出 + 立刻进入 12 小时冷却 ——
            if (cur == null || !me.equals(cur.owner())) {
                player.displayClientMessage(Component.literal("§c这个展示位不是你的"), false);
                return;
            }
            cab.setSlotAndSync(slot, null);
            KcardCabinetDisplayRules.endDisplayManually(me, now);
            sendState(player, bp, cab);
            player.displayClientMessage(Component.literal(
                "§7已取下展示卡（" + SLOT_NAMES[slot] + "），进入 12 小时放置冷却"), false);
            return;
        }

        // —— 放卡/换卡：服务端重新核对该玩家是否真的持有这张卡（不信任客户端上报）——
        if (!KcardOwnershipCache.fresh(player.getUUID())
            || !KcardOwnershipCache.owns(player.getUUID(), v.key())) {
            player.displayClientMessage(Component.literal(
                "§c网站账本里没有这张 K 卡的持有记录（点「刷新」重查）"), false);
            return;
        }

        if (cur != null) {
            // 槽位已被占：只能换自己的卡，且保留原到期时刻（换卡不重置计时）
            if (!me.equals(cur.owner())) {
                player.displayClientMessage(Component.literal(
                    "§c该展示位属于 " + cur.owner() + "，不能放置"), false);
                return;
            }
            cab.setSlotAndSync(slot, new KcardDisplayCabinetBlockEntity.Slot(
                me, v.cardId(), KcardVariant.LEVEL, v.finish(), v.back(), v.fx(),
                cur.expiresAt(), 0));
            // 兼容旧版付费租约：把 BE 里的到期时刻纳进规则（已存在则保留更晚的）
            KcardCabinetDisplayRules.adoptDisplay(me, cur.expiresAt());
            sendState(player, bp, cab);
            player.displayClientMessage(Component.literal(
                "§a已更换展示卡（展示时间不重置，剩余 " + fmt(cur.expiresAt() - now) + "）"), false);
            return;
        }

        // —— 空位：新开一轮 24 小时展示 ——
        int own = findOwnActiveSlot(cab, me, now);
        if (own >= 0) {
            player.displayClientMessage(Component.literal(
                "§c你已在" + SLOT_NAMES[own] + "有展示位（剩余 "
                    + fmt(cab.slot(own).expiresAt() - now) + "），同一时间只能展示一张卡"), false);
            return;
        }
        long active = KcardCabinetDisplayRules.activeDisplayUntil(me, now);
        if (active > now) {
            player.displayClientMessage(Component.literal(
                "§c你已有一个展示位（剩余 " + fmt(active - now) + "），同一时间只能展示一张卡"), false);
            return;
        }
        long cd = KcardCabinetDisplayRules.cooldownUntil(me, now);
        if (cd > now) {
            player.displayClientMessage(Component.literal(
                "§c放置冷却中：剩余 " + fmt(cd - now) + "，冷却结束后才能再次放置"), false);
            return;
        }

        long expiresAt = now + KcardCabinetStateS2C.DISPLAY_MS;
        cab.setSlotAndSync(slot, new KcardDisplayCabinetBlockEntity.Slot(
            me, v.cardId(), KcardVariant.LEVEL, v.finish(), v.back(), v.fx(), expiresAt, 0));
        KcardCabinetDisplayRules.startDisplay(me, now);
        sendState(player, bp, cab);
        player.displayClientMessage(Component.literal(
            "§a已放置展示卡（" + SLOT_NAMES[slot] + "）：免费展示 24 小时，结束后冷却 12 小时"), false);
    }

    /**
     * 把 BE 当前六槽打包成快照发给发起人（面板是 S2C 驱动，不看 BE）。
     * coins/prices 旧字段仅为兼容保留：展示柜已免费，客户端界面也不再显示价格。
     */
    private static void sendState(ServerPlayer player, BlockPos bp, KcardDisplayCabinetBlockEntity cab) {
        long now = System.currentTimeMillis();
        KcardCabinetStateS2C.CabinetSlot[] slots = new KcardCabinetStateS2C.CabinetSlot[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            KcardDisplayCabinetBlockEntity.Slot s = cab.slot(i);
            if (s == null) continue;
            slots[i] = new KcardCabinetStateS2C.CabinetSlot(
                s.owner(), s.cardId(), s.level(), s.finish(), s.back(), s.fx(),
                s.expiresAt(), s.pricePerDay());
        }
        long cd = KcardCabinetDisplayRules.cooldownUntil(player.getGameProfile().getName(), now);
        ServerPlayNetworking.send(player,
            new KcardCabinetStateS2C(bp.asLong(), -1L, new int[SLOTS], slots, cd));
    }

    /** 该玩家在本柜是否有未结束的展示位（跨槽唯一性；旧版付费租约也纳入）。 */
    private static int findOwnActiveSlot(KcardDisplayCabinetBlockEntity cab, String me, long now) {
        for (int i = 0; i < SLOTS; i++) {
            KcardDisplayCabinetBlockEntity.Slot s = cab.slot(i);
            if (s != null && me.equals(s.owner()) && s.cardId() != null && !s.cardId().isEmpty()
                && now < s.expiresAt()) {
                return i;
            }
        }
        return -1;
    }

    /** 剩余时间文案（h/m；与服务端提示、界面同一口径）。 */
    static String fmt(long ms) {
        long m = Math.max(0L, ms) / 60_000L;
        long h = m / 60L;
        long min = m % 60L;
        return h > 0 ? h + "h" + (min < 10 ? "0" : "") + min + "m" : min + "m";
    }
}
