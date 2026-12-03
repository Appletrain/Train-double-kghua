package com.cowboymod.warden;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 监守者手臂的两种形态（用户 2026-10-21 / 3.4.29）。
 *
 * <ul>
 *   <li><b>普通形态</b>：一直以来的样子——手臂套在手上，双臂换成监守者手臂贴图，
 *       右键抬手攻击。只属于「对局中的监守者，且愤怒 &lt; 600」。</li>
 *   <li><b>特殊形态</b>：单手握拳的悬浮手臂（源 {@code 模型动画/监守者手臂600怒以上动画.bbmodel}），
 *       悬浮在玩家右侧，不进手部槽。三条动画：起始 → 循环，右键时插播上勾拳。
 *       非监守者玩家、以及大厅/局末等「常态」一律是特殊形态；
 *       监守者愤怒 ≥ {@link WardenConstants#INVINCIBLE_ANGER}（600）后也从普通切换为特殊。</li>
 * </ul>
 *
 * <p><b>两种形态只改表现，机制零变化</b>：物品仍是同一个 {@code western_cowboy:warden_arm}，
 * 攻击 CD / 伤害 / 商店 / 角色逻辑全部照旧；特殊形态只是把「手上的模型」换成
 * 「玩家旁边的烘焙模型」。</p>
 *
 * <p>形态判定必须让所有客户端一致（否则别人看你还是套在手上），所以服务端每 tick 把
 * {@link WardenItems#ARM_SPECIAL} 数据组件写到物品栈上——组件随物品栈/装备栏同步，
 * 客户端渲染只读这个组件，不各自猜。</p>
 *
 * <p><b>物品图标</b>：始终是原先那条手臂模型（{@code models/item/warden_arm.json}，
 * 3.4.33 起从 3.4.28 恢复、无 overrides）；3.4.30~3.4.32 曾短暂改成恒定单手握拳，
 * 用户 2026-10-21 实机反馈「换回之前的图标」已撤回。形态只影响世界内模型，不影响图标。</p>
 */
public final class WardenArmForm {
    private WardenArmForm() {}

    /**
     * 服务端权威判定：该玩家此刻持有的手臂应该是特殊形态吗？
     *
     * <p>非监守者（含大厅、局末、旁观/无角色）→ 特殊；对局中的监守者 → 仅愤怒 ≥600 时特殊。
     */
    public static boolean shouldUseSpecial(Player player) {
        if (player == null) return false;
        if (!WardenRuntime.isWarden(player)) return true;
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        return comp != null && comp.isInvincible();
    }

    /** 物品栈是否已被服务端标记为特殊形态（客户端渲染唯一依据；物品图标 3.4.30 起恒定拳头）。 */
    public static boolean isSpecialStack(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.is(WardenItems.WARDEN_ARM)
                && Boolean.TRUE.equals(stack.get(WardenItems.ARM_SPECIAL));
    }

    /** 主手/副手里有没有特殊形态的手臂 → 是否绘制悬浮拳。 */
    public static boolean hasSpecialArm(Player player) {
        return player != null
                && (isSpecialStack(player.getMainHandItem())
                    || isSpecialStack(player.getOffhandItem()));
    }
}
