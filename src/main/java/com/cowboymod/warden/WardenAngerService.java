package com.cowboymod.warden;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 愤怒结算与档位效果（方案 §9；2026-10-19 数值重设计，人数不封顶）。
 *
 * 每 20 tick（1s）结算一次：
 *   愤怒 > 650：无视任何声源，固定 -4/s，不增加；降到 650 恢复下面的规则（2026-10-20）
 *   愤怒 ≤ 650：
 *     收益 = 小范围来源 × 0.5 + 小范围外来源 × 0.2   （人数不封顶，结算结果封顶 650）
 *     衰减 = 小范围有人 ? 0
 *          : 大范围有人 ? 0.02 × 存活人数
 *          :              0.30 × 存活人数（仅此档为原 0.10 的三倍）
 *
 * 典型节奏（<600、只有近距来源、不衰减时）：1 人约 20 分钟到 600；3 人约 6 分 40 秒；
 * 10 人约 2 分钟；20 人约 1 分钟；30 人约 40 秒；40 人约 30 秒。
 * 30~40 人抱团时收益线性叠加，监守者会显著变强（用户 2026-10-19 口径）。
 * 尖啸体沿用同一收益口径（见 {@link WardenShriekerService#accrueAnger}）。
 *
 * 档位阈值：100 / 200 / 300 / 600（手臂 CD 取最高档，不叠加）。
 * 600 档：无敌（见 {@link WardenPlayerComponent#isInvincible()}）+ 额外加速 2
 * （3.4.43 起与玩家原有的加速等级叠加，见 {@link WardenSpeedService}）。
 * 3.4.9 起旧「临时护盾（90s 冷却）」已整体移除。
 */
public final class WardenAngerService {
    private WardenAngerService() {}

    public static void settle(ServerPlayer warden) {
        // 3.4.42：SRE 死亡=切旁观者（血量不变、isAlive 仍为 true），
        // 死亡后必须停止愤怒结算，否则旁观者也能涨到 600 触发全场专属音乐。
        if (warden == null || warden.isSpectator() || !warden.isAlive()) return;
        WardenPlayerComponent comp = WardenPlayerComponent.get(warden);
        double current = comp.getAnger();

        // 650 以上：全部声源逻辑失效，固定每秒 -4，不再增加（650 本身仍按常态计算）。
        if (current > WardenConstants.ANGER_HIGH_THRESHOLD) {
            comp.setAnger(Math.max(0.0D, current - WardenConstants.ANGER_HIGH_DECAY_PER_SECOND));
            applyTierEffects(warden, comp);
            return;
        }

        ServerLevel level = warden.serverLevel();
        Vec3 chest = WardenConstants.chest(warden);

        int small = WardenSoundLedger.countSources(
                level, chest, comp.smallRadius(), WardenConstants.SOUND_MEMORY_TICKS, warden.getUUID());
        int large = WardenSoundLedger.countSources(
                level, chest, comp.largeRadius(), WardenConstants.SOUND_MEMORY_TICKS, warden.getUUID());

        double gain = WardenConstants.angerGain(small, large);
        double decay = WardenConstants.angerDecay(small, large, alivePlayers(warden));

        // 常态封顶 650（用户 2026-10-20：650 以内正常计算，超过 650 的部分只降不升）。
        double next = Math.min(WardenConstants.ANGER_HIGH_THRESHOLD, current + gain - decay);
        comp.setAnger(Math.max(0.0D, next));
        applyTierEffects(warden, comp);
    }

    /** 当前存活玩家数（全服、不含旁观者；含监守者本人），用于按人数缩放衰减。 */
    private static int alivePlayers(ServerPlayer warden) {
        MinecraftServer server = warden.getServer();
        if (server == null) return 1;
        int alive = 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.isSpectator() || !player.isAlive()) continue;
            alive++;
        }
        return Math.max(1, alive);
    }

    /**
     * 300 档起常驻加速 I；600 档升级为加速 II。
     * 3.4.43 起改为「叠加」：玩家身上原本已有加速等级时，结果 = 原有等级 + 档位加成
     * （例如 600 档且原本有加速 I → 加速 III），见 {@link WardenSpeedService}。
     */
    public static void applyTierEffects(ServerPlayer warden, WardenPlayerComponent comp) {
        WardenSpeedService.applyTierSpeed(warden, comp);
    }

}
