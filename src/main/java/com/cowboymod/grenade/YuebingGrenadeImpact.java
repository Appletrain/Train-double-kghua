package com.cowboymod.grenade;

import com.cowboymod.grenade.network.YuebingBoomS2C;
import com.habitrain.lottery.api.skin.SkinImpactContext;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 玥饼手雷的皮肤 impact 回调（服务端）。
 *
 * <p>上游 {@code GrenadeImpactEffectMixin} 在 {@code GrenadeEntity.method_7488}（onHit）HEAD
 * 调 {@code SkinEffectRuntime.dispatchImpact}，我们把爆点广播给附近玩家，客户端据此播放
 * 烘焙的「爆炸」模型。同一个 mixin 的 redirect 会把这次爆炸的三次 {@code method_14199}
 * 粒子包全部返回 0——烟雾/爆炸粒子/物品碎片都没有了，只留音效与击杀结算。
 *
 * <p>半径 64 格：原版爆炸伤害只有 4 格，64 格足够覆盖任何能看见爆点的玩家；再远的人
 * 本来也看不到（并且省掉无用的包）。
 */
public final class YuebingGrenadeImpact {

    /** 广播半径（格）。 */
    private static final double RADIUS = 64.0D;

    private YuebingGrenadeImpact() {}

    public static void onImpact(SkinImpactContext ctx) {
        if (ctx == null || !YuebingGrenade.SKIN_ID.equals(ctx.id())) return;
        ServerLevel level = ctx.level();
        Vec3 pos = ctx.position();
        if (level == null || pos == null) return;

        YuebingBoomS2C payload = new YuebingBoomS2C(pos.x, pos.y + 0.1D, pos.z);
        double r2 = RADIUS * RADIUS;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(pos) <= r2) {
                ServerPlayNetworking.send(player, payload);
            }
        }
    }
}
