package com.cowboymod.warden;

import io.wifi.starrailexpress.contract.match.PlayerParticipation;
import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.particle.SonicRingParticleOptions;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.game.GameUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.init.ModEffects;

import java.util.ArrayList;
import java.util.List;

/**
 * 幽匿声爆（3.4.45）：蓄力音波武器。
 *
 * <p>几何口径（用户 2026-10-22）：
 * <ul>
 *   <li>射程 = 蓄力 3 格/秒，最低 3 格（不到 1s 也算 3 格），5s 封顶 15 格；</li>
 *   <li>0~5 格：以瞄准方向为轴、半角 arctan(1/5)≈11.31° 的<b>圆锥</b>；</li>
 *   <li>5 格之后：半径固定为 1 格的<b>圆柱</b>；</li>
 *   <li>只要玩家 AABB 有一点在范围内就击杀（走 SRE killPlayer，护盾可抵挡）；</li>
 *   <li>不判视线/掩体（音波穿墙）。</li>
 * </ul>
 * 命中判定在目标 AABB 上取 5×5×5 采样点（含 8 个角点），一次性开销可忽略。
 */
public final class WardenSonicBombService {
    private WardenSonicBombService() {}

    /**
     * 释放一次音波：先放特效，再结算击杀，最后原地外放音效。
     *
     * @return 本次命中的玩家数
     */
    public static int fire(ServerPlayer player, double distance) {
        if (player == null || !player.isAlive() || player.isSpectator()) return 0;
        ServerLevel level = player.serverLevel();
        SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(level).orElse(null);
        if (game == null || !game.isRunning()) return 0;
        if (WesternCowboyComponent.isSafeTime(player)) return 0;
        if (player.hasEffect(ModEffects.USED_BANED)) return 0;

        Vec3 origin = player.getEyePosition();
        Vec3 dir = player.getLookAngle();

        // 特效：每 3 格一个原版音波圆圈，越远越大（3 格至少 1 个）
        int rings = (int) Math.floor(distance / WardenConstants.SONIC_BOMB_RING_SPACING);
        for (int i = 1; i <= rings; i++) {
            Vec3 pos = origin.add(dir.scale(WardenConstants.SONIC_BOMB_RING_SPACING * i));
            float scale = WardenConstants.SONIC_BOMB_RING_BASE_SCALE
                    + WardenConstants.SONIC_BOMB_RING_SCALE_STEP * (i - 1);
            level.sendParticles(new SonicRingParticleOptions(scale),
                    pos.x, pos.y, pos.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
        }

        List<ServerPlayer> hits = new ArrayList<>();
        for (ServerPlayer target : level.players()) {
            if (target == player || !PlayerParticipation.isActive(target)) continue;
            if (!intersects(target.getBoundingBox(), origin, dir, distance)) continue;
            hits.add(target);
        }
        for (ServerPlayer target : hits) {
            // spawnBody=true 与手臂一致；护盾在 SRE GameMode.killPlayer 内部结算。
            GameUtils.killPlayer(target, true, player, GameConstants.DeathReasons.GRENADE);
        }

        level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_SONIC_BOOM,
                SoundSource.PLAYERS, 1.5F, 1.0F);
        return hits.size();
    }

    /** 蓄力 tick → 射程（格）：<1s 固定 3 格，之后 3 格/秒，封顶 15 格。 */
    public static double chargeDistance(int elapsedTicks) {
        double distance = WardenConstants.SONIC_BOMB_BLOCKS_PER_SECOND * elapsedTicks / 20.0D;
        return Math.max(WardenConstants.SONIC_BOMB_MIN_DISTANCE,
                Math.min(WardenConstants.SONIC_BOMB_MAX_DISTANCE, distance));
    }

    /** AABB 上取 5×5×5 采样点（含 8 角点），任一点落入锥/柱即命中。 */
    static boolean intersects(AABB box, Vec3 origin, Vec3 dir, double distance) {
        for (int ix = 0; ix <= 4; ix++) {
            double x = box.minX + (box.maxX - box.minX) * ix / 4.0D;
            for (int iy = 0; iy <= 4; iy++) {
                double y = box.minY + (box.maxY - box.minY) * iy / 4.0D;
                for (int iz = 0; iz <= 4; iz++) {
                    double z = box.minZ + (box.maxZ - box.minZ) * iz / 4.0D;
                    if (contains(origin, dir, distance, x, y, z)) return true;
                }
            }
        }
        return false;
    }

    /** 单点是否在「0~5 格圆锥 + 5 格后等半径圆柱」内。 */
    static boolean contains(Vec3 origin, Vec3 dir, double distance, double x, double y, double z) {
        double dx = x - origin.x;
        double dy = y - origin.y;
        double dz = z - origin.z;
        double t = dx * dir.x + dy * dir.y + dz * dir.z;
        if (t < 0.0D || t > distance) return false;
        double rx = dx - dir.x * t;
        double ry = dy - dir.y * t;
        double rz = dz - dir.z * t;
        double radialSq = rx * rx + ry * ry + rz * rz;
        double radius = Math.min(t, WardenConstants.SONIC_BOMB_CONE_LENGTH)
                * WardenConstants.SONIC_BOMB_TAN_HALF_ANGLE;
        return radialSq <= radius * radius;
    }
}
