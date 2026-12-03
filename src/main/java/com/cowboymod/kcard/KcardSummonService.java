package com.cowboymod.kcard;

import com.cowboymod.kcard.network.KcardActionC2S;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端召唤/刷新处理（C2S {@link KcardActionC2S} 的落点，主线程执行）。
 *
 * <p>召唤授权链：客户端点「召唤」只上报 variantKey——真正给不给由服务端说了算：
 * <ol>
 *   <li>持有缓存（网站 kcard.holdings 回包）有效且命中 → 给卡；</li>
 *   <li>缓存有效但未命中 → 拒绝（网站账本已不持有，可能已出售/交换）；</li>
 *   <li>缓存过期/不存在 → 挂起请求 + 重查网站，回包核对通过后补发（见 {@link #onHoldings}）。</li>
 * </ol>
 * 给物品不写网站、不扣持有——网站账本不受游戏内召唤影响（只读铁律）。
 */
public final class KcardSummonService {
    private KcardSummonService() {}

    /** 轻量限速：同一玩家 400ms 内只处理一个动作（防连点刷包；纪念品零价值，不做更重的风控）。 */
    private static final long ACTION_MIN_MS = 400;
    private static final Map<UUID, Long> LAST_ACTION_MS = new ConcurrentHashMap<>();

    /** 轻量限速（召唤/刷新/佩戴共用同一位；超频静默丢弃）。 */
    private static boolean throttled(ServerPlayer player) {
        long now = System.currentTimeMillis();
        Long last = LAST_ACTION_MS.get(player.getUUID());
        if (last != null && now - last < ACTION_MIN_MS) return true;
        LAST_ACTION_MS.put(player.getUUID(), now);
        return false;
    }

    /** C2S 入口（已由包接收器切回主线程）。 */
    public static void handleAction(ServerPlayer player, KcardActionC2S payload) {
        // 「打开面板」（M5.5 展示柜方块伸出部分的客户端补命中 → C2S）：置于通用限速之前，
        // openPanel 内自带限速——否则与前端 400ms 内的其它动作互相吃包。
        if (KcardActionC2S.OPEN.equals(payload.action())) {
            openPanel(player, payload.pos());
            return;
        }
        if (throttled(player)) return;
        switch (payload.action()) {
            case KcardActionC2S.REFRESH -> refresh(player, payload.pos());
            case KcardActionC2S.SUMMON -> summon(player, payload.variantKey());
            default -> { /* 未知动作静默忽略（旧客户端/改包） */ }
        }
    }

    /** 打开 K 卡面板（/kcard：无柜子上下文）。 */
    public static void openPanel(ServerPlayer player) {
        openPanel(player, 0L);
    }

    /**
     * 打开 K 卡面板（/kcard 与展示柜方块共用的入口）：重查网站，回包后由客户端 KcardClientNet
     * 打开/刷新浏览界面（打开时刻列表已就绪）。文案与 {@code /kcard} 保持一致。
     *
     * @param pos {@code BlockPos.asLong}；0 = 普通打开（无展示柜页签），≠0 = 从该柜子打开
     *            （网站回包带 pos + 补发 cabinet.state，界面显示「展示柜」页签）
     */
    public static void openPanel(ServerPlayer player, long pos) {
        if (throttled(player)) return;
        pos = sanitizePos(player, pos);
        if (KcardBridge.sendQuery(player, pos)) {
            player.displayClientMessage(Component.literal("§7正在从列车小网站获取你的传说K卡…"), true);
        } else {
            player.displayClientMessage(Component.literal("§c列车网站未连接，暂时无法查看K卡，请稍后再试"), false);
        }
    }

    /** 界面「刷新」：重查网站，回包会更新持有缓存并原地刷新列表（见 KcardClientNet）。 */
    private static void refresh(ServerPlayer player, long pos) {
        // 10-06：带柜子位置刷新（pos≠0 时回包带回 pos + 补发 cabinet.state，展示柜页签不被刷没）
        pos = sanitizePos(player, pos);
        if (KcardBridge.sendQuery(player, pos)) {
            player.displayClientMessage(Component.literal("§7正在刷新K卡持有…"), true);
        } else {
            player.displayClientMessage(Component.literal("§c列车网站未连接，暂时无法刷新K卡，请稍后再试"), false);
        }
    }

    /**
     * 柜子上下文（改包）防线：pos≠0 时必须是展示柜方块、且玩家距离 ≤64 格；不合法一律降级为 0
     * （普通打开/刷新，不报错不打断），与 {@code KcardCabinetBridge.MAX_DIST_SQ} 同口径。
     */
    private static long sanitizePos(ServerPlayer player, long pos) {
        if (pos == 0L) return 0L;
        try {
            net.minecraft.core.BlockPos bp = net.minecraft.core.BlockPos.of(pos);
            if (!(player.level().getBlockState(bp).getBlock()
                instanceof com.kghua.npcai.block.KcardDisplayCabinetBlock)) {
                return 0L;   // 拆了/换成别的方块
            }
            if (player.distanceToSqr(bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5) > 64.0 * 64.0) {
                return 0L;   // 距离过远
            }
            return pos;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void summon(ServerPlayer player, String variantKey) {
        KcardVariant v = KcardVariant.fromKey(variantKey);
        if (v == null) {
            player.displayClientMessage(Component.literal("§c无效的K卡数据，请刷新后重试"), false);
            return;
        }
        UUID id = player.getUUID();
        if (KcardOwnershipCache.fresh(id)) {
            if (KcardOwnershipCache.owns(id, variantKey)) {
                give(player, v);
            } else {
                player.displayClientMessage(Component.literal(
                    "§c网站账本里没有这张 K 卡的持有记录（可能已出售或交换，点「刷新」重查）"), false);
            }
            return;
        }
        // 缓存过期/不存在：不能凭旧数据给卡 → 挂起 + 重查，回包后由 onHoldings 补发。
        KcardOwnershipCache.setPending(id, variantKey);
        if (KcardBridge.sendQuery(player)) {
            player.displayClientMessage(Component.literal("§7正在向列车小网站核对持有，请稍候…"), true);
        } else {
            KcardOwnershipCache.clearPending(id);
            player.displayClientMessage(Component.literal("§c列车网站未连接，暂时无法召唤K卡，请稍后再试"), false);
        }
    }

    /** 网站回包已写入缓存后调用（KcardWebHandler）：若之前有挂起请求（召唤/佩戴），按动作核对接续。 */
    public static void onHoldings(ServerPlayer player) {
        KcardOwnershipCache.Pending pending = KcardOwnershipCache.takePending(player.getUUID());
        if (pending == null) return;
        KcardVariant v = KcardVariant.fromKey(pending.variantKey());
        if (v == null) return;
        if (!KcardOwnershipCache.owns(player.getUUID(), pending.variantKey())) {
            player.displayClientMessage(Component.literal(
                "§c网站账本里没有这张 K 卡的持有记录（可能已出售或交换）"), false);
            return;
        }
        if (pending.action() == KcardOwnershipCache.ACTION_WEAR) {
            applyWear(player, v, pending.slot());
        } else {
            give(player, v);
        }
    }

    // ---- 佩戴（单卡槽 · 三位置；授权链与召唤完全同构：网站只读、组件只在服务端写） ----

    /** C2S 入口（{@code KcardWearC2S}，已切回主线程）：variant==null = 取下。 */
    public static void handleWear(ServerPlayer player, @Nullable KcardVariant variant, int slot) {
        if (throttled(player)) return;
        if (variant == null) {
            KcardWearComponent c = KcardWearComponent.KEY.get(player);
            if (c.wearing()) {
                c.clearWear();
                player.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.MASTER, 0.6f, 1.6f);
                player.displayClientMessage(Component.literal("§7已取下佩戴的K卡"), true);
            }
            return;
        }
        if (slot < KcardWearComponent.SLOT_WRIST || slot > KcardWearComponent.SLOT_SHOULDER) {
            return; // 槽位越界：改包防御，静默忽略
        }
        UUID id = player.getUUID();
        String key = variant.key();
        if (KcardOwnershipCache.fresh(id)) {
            if (KcardOwnershipCache.owns(id, key)) {
                applyWear(player, variant, slot);
            } else {
                player.displayClientMessage(Component.literal(
                    "§c网站账本里没有这张 K 卡的持有记录（可能已出售或交换，点「刷新」重查）"), false);
            }
            return;
        }
        // 缓存过期/不存在：同样先挂起 + 重查，回包后由 onHoldings 接续。
        KcardOwnershipCache.setPendingWear(id, key, slot);
        if (KcardBridge.sendQuery(player)) {
            player.displayClientMessage(Component.literal("§7正在向列车小网站核对持有，请稍候…"), true);
        } else {
            KcardOwnershipCache.clearPending(id);
            player.displayClientMessage(Component.literal("§c列车网站未连接，暂时无法佩戴K卡，请稍后再试"), false);
        }
    }

    /** 写佩戴组件（服务端权威）+ 同步（CCA 自动广播给本人与追踪者）+ 反馈。 */
    private static void applyWear(ServerPlayer player, KcardVariant v, int slot) {
        KcardWearComponent.KEY.get(player).setWear(v, (byte) slot);
        player.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.MASTER, 0.7f, 1.4f);
        String fx = KcardCatalog.fxLabel(v.fx());
        player.displayClientMessage(Component.literal(
            "§a已佩戴到" + slotLabel(slot) + "：§6" + KcardCatalog.title(v.cardId())
                + " §7· " + KcardCatalog.finishLabel(v.finish()) + " · " + KcardCatalog.backLabel(v.back())
                + (fx.isEmpty() ? "" : " §7· " + fx)), false);
    }

    /** 槽位中文名（与浏览界面 chips 的显示名一致；M5.5：槽位 2 按演示模型命名「肩膀」）。 */
    public static String slotLabel(int slot) {
        return switch (slot) {
            case KcardWearComponent.SLOT_CHEST -> "胸口";
            case KcardWearComponent.SLOT_SHOULDER -> "肩膀";
            default -> "手腕";
        };
    }

    /** 给卡（不写网站、不扣持有）。背包满时掉落脚下——纪念品，不丢就行。 */
    private static void give(ServerPlayer player, KcardVariant v) {
        // 单卡规则（M5.5，用户拍板）：召唤=替换——发新卡前先清空背包里的全部K卡
        // （clearOrCountMatchingItems 覆盖主背包/盔甲/副手/合成格/光标堆；-1=全清），
        // 保证玩家同一时间只持有一张；玩家自己丢弃后背包无卡即可再召唤。
        // 掉落物/展示框/箱子一律不动（可自由赠送的既有口径）。
        int removed = player.getInventory().clearOrCountMatchingItems(
            s -> s.is(KcardMod.KCARD), -1, player.inventoryMenu.getCraftSlots());
        ItemStack stack = new ItemStack(KcardMod.KCARD);
        stack.set(KcardComponents.KCARD_VARIANT, v);
        if (!player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
        if (removed > 0) {
            // 清卡后同步客户端容器（背包/合成格），防客户端残留幽灵物品
            player.containerMenu.broadcastChanges();
            player.inventoryMenu.slotsChanged(player.getInventory());
        }
        player.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.MASTER, 0.8f, 1.2f);
        String fx = KcardCatalog.fxLabel(v.fx());
        player.displayClientMessage(Component.literal(
            (removed > 0 ? "§7（已收回之前的K卡，同一时间只能持有一张）" : "")
                + "§a已召唤传说K卡：§6" + KcardCatalog.title(v.cardId())
                + " §7· " + KcardCatalog.finishLabel(v.finish()) + " · " + KcardCatalog.backLabel(v.back())
                + (fx.isEmpty() ? "" : " §7· " + fx)
                + "§a（纪念品，可自由赠送）"), false);
    }
}
