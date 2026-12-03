package com.cowboymod.warden;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

import java.util.Map;

/**
 * 愤怒档位的加速效果（3.4.43 用户口径：叠加而不是覆盖）。
 *
 * <p>原本：300 档「给加速 I」、600 档「给加速 II」，如果玩家身上已有其它来源的
 * 加速效果，会被直接顶成固定等级。现在改为<b>在该等级基础上增加</b>：
 * 600 档加成 2，原本没有加速 → 加速 II；原本已有加速 I → 加速 III。
 *
 * <p>实现：外部来源的加速由 {@code WardenSpeedMixin} 在 {@code LivingEntity#addEffect}
 * 处记录（等级 → 到期 tick），每个结算周期取「仍然有效的外部最高等级 + 档位加成」
 * 作为目标等级。目标等级低于当前等级时（外部加速到期或档位下降）必须先
 * {@code removeEffect} 再重加——原版 {@code addEffect} 只会升级不会降级。
 *
 * <p>本模组自己的 {@code addEffect} 调用期间置位 {@link #internalApply}，
 * mixin 不会把它记成外部来源。
 */
public final class WardenSpeedService {
    private WardenSpeedService() {}

    /** 每 20t 刷新一次，40t 时长；掉档后最多 2s 自然消失。 */
    private static final int REFRESH_TICKS = 40;

    /** 本模组自己调用 addEffect/removeEffect 时置位（服务端主线程，try/finally 复原）。 */
    private static boolean internalApply;

    public static boolean isInternalApply() {
        return internalApply;
    }

    /** 记录外部来源的加速效果（由 mixin 调用，仅服务端玩家）。 */
    public static void recordExternal(ServerPlayer player, MobEffectInstance instance) {
        if (player == null || instance == null) return;
        if (!WardenRuntime.isWarden(player)) return;
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return;
        int level = instance.getAmplifier() + 1;
        long until = player.level().getGameTime() + instance.getDuration();
        comp.externalSpeedUntil().merge(level, until, (a, b) -> Math.max(a, b));
    }

    /** 每 20t（愤怒结算时）按「外部加速等级 + 档位加成」刷新加速效果。 */
    public static void applyTierSpeed(ServerPlayer warden, WardenPlayerComponent comp) {
        if (warden == null || comp == null) return;
        long now = warden.level().getGameTime();
        Map<Integer, Long> external = comp.externalSpeedUntil();
        MobEffectInstance current = warden.getEffect(MobEffects.MOVEMENT_SPEED);
        if (current == null) {
            // 加速被彻底清空（奶桶/死亡/回合重置）：外部记录一并作废
            external.clear();
        } else {
            external.values().removeIf(until -> until <= now);
        }

        int externalLevel = 0;
        for (int level : external.keySet()) {
            externalLevel = Math.max(externalLevel, level);
        }

        int bonus = tierBonus(comp.getAnger());
        int target = externalLevel + bonus;
        if (target <= 0) {
            comp.setAppliedSpeedLevel(0);
            return;
        }

        int observed = current == null ? 0 : current.getAmplifier() + 1;
        if (current != null && observed > target && observed > comp.getAppliedSpeedLevel()) {
            // 观察到的等级比「目标」和「我们上次给出的总等级」都高：这是没有经过 addEffect
            // 记录的外部等级（例如 forceAddEffect），把它当外部来源保留，避免反而把它降级掉。
            external.merge(observed, now + current.getDuration(), (a, b) -> Math.max(a, b));
            target = observed + bonus;
        }
        if (observed > target) {
            // 需要降级：原版 addEffect 不会降级，先移除（外部效果已由我们并入目标等级）
            internalApply = true;
            try {
                warden.removeEffect(MobEffects.MOVEMENT_SPEED);
            } finally {
                internalApply = false;
            }
        }
        internalApply = true;
        try {
            warden.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SPEED,
                    REFRESH_TICKS, target - 1, false, false, true));
        } finally {
            internalApply = false;
        }
        comp.setAppliedSpeedLevel(target);
    }

    /** 愤怒档位加成：600 档 +2，300 档 +1，其余 0。 */
    private static int tierBonus(double anger) {
        if (anger >= WardenConstants.INVINCIBLE_ANGER) return 2;
        return WardenConstants.angerTier(anger) >= 300 ? 1 : 0;
    }
}
