package com.cowboymod;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;

/**
 * 破法立场（牛仔对决专用状态）：
 * 效果栏显示名「破法立场」。禁背包/禁技能的实际拦截由 SRE 原生的
 * SKILL_BANED（RoleSkill.beginUse/AbilityHandler 检查）与 INVENTORY_BANED 承担，
 * 本效果仅作为该状态的命名载体与可见标记。
 */
public class SpellBreakStanceEffect extends MobEffect {
    public SpellBreakStanceEffect() {
        super(MobEffectCategory.HARMFUL, 0xFF9C27B0); // 紫
    }
}
