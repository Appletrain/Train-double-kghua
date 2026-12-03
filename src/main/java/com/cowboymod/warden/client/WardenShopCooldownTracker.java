package com.cowboymod.warden.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;

import java.util.HashMap;
import java.util.Map;

/**
 * 客户端冷却记录（3.4.37）：把本地玩家收到的原版物品冷却写入/移除抄一份，
 * 用于商店图标冷却罩与悬停剩余秒数。
 *
 * <p>原版 {@code ItemCooldowns} 只对外暴露 {@code isOnCooldown} /
 * {@code getCooldownPercent}，拿不到「还剩多少 tick」和「这次冷却总时长」。
 * 熄灯（BLACKOUT）冷却会被不同杀手反复覆盖（个人 180s ↔ 全局 80s，用户口径：
 * 别人熄灯后自己的深暗之域冷却立刻变成 80s），因此必须按**最后一次写入**的
 * 总时长与结束时刻来算，不能套固定常数。
 *
 * <p>写入点见 {@code com.cowboymod.mixin.client.WardenItemCooldownTrackerMixin}
 * （客户端 mixin：拦截本地玩家 ItemCooldowns 的 addCooldown/removeCooldown）。
 */
public final class WardenShopCooldownTracker {
    private WardenShopCooldownTracker() {}

    /** item → [结束时刻(gameTime), 本次总时长(tick)] */
    private static final Map<Item, long[]> ACTIVE = new HashMap<>();

    /** 客户端收到冷却写入（addCooldown）。ticks ≤ 0 视为清除。 */
    public static void record(Item item, int ticks) {
        Minecraft mc = Minecraft.getInstance();
        if (item == null || mc.level == null) return;
        if (ticks <= 0) {
            ACTIVE.remove(item);
            return;
        }
        ACTIVE.put(item, new long[]{mc.level.getGameTime() + ticks, ticks});
    }

    public static void clear(Item item) {
        if (item != null) ACTIVE.remove(item);
    }

    /** 剩余 tick（0 = 不在冷却）。 */
    public static long remainingTicks(Item item) {
        Minecraft mc = Minecraft.getInstance();
        if (item == null || mc.level == null) return 0L;
        long[] entry = ACTIVE.get(item);
        if (entry == null) return 0L;
        long left = entry[0] - mc.level.getGameTime();
        if (left <= 0L) {
            ACTIVE.remove(item);
            return 0L;
        }
        return left;
    }

    /** 剩余比例（1.0 = 刚写入，0 = 无冷却）。 */
    public static float fraction(Item item) {
        long[] entry = ACTIVE.get(item);
        if (entry == null || entry[1] <= 0L) return 0.0F;
        long left = remainingTicks(item);
        if (left <= 0L) return 0.0F;
        return Math.min(1.0F, (float) left / (float) entry[1]);
    }
}
