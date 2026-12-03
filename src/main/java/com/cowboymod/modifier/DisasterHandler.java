package com.cowboymod.modifier;

import io.wifi.starrailexpress.event.OnPlayerDeath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * 招灾：持有者死亡时改变天气。
 *
 * <p>口径（用户原话）：不是暴雨天就改成暴雨天，是暴雨天就改成暴雪天。
 * 上游地图天气枚举只有 clear / rain / thunder 三档，映射为：
 * 不下雨 → rain；下雨未打雷 → thunder；已经在打雷 → 保持（已是最高档）。
 *
 * <p>天气是全局的（ServerLevel#setWeatherParameters），全服可见；持续 120000t ≈ 100 分钟，
 * 足够覆盖一局。
 */
public final class DisasterHandler {

    private static final int WEATHER_TICKS = 120_000;

    private DisasterHandler() {}

    public static void register() {
        OnPlayerDeath.EVENT.register(DisasterHandler::onPlayerDeath);
    }

    private static void onPlayerDeath(Player player, ResourceLocation deathReason) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        if (!ModifierUtil.has(serverPlayer, CowboyModifiers.DISASTER)) return;

        ServerLevel level = serverPlayer.serverLevel();
        if (!level.isRaining()) {
            level.setWeatherParameters(0, WEATHER_TICKS, true, false);
        } else if (!level.isThundering()) {
            level.setWeatherParameters(0, WEATHER_TICKS, true, true);
        }
    }
}
