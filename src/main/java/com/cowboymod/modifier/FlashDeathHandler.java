package com.cowboymod.modifier;

import io.wifi.starrailexpress.event.OnPlayerDeath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.noellesroles.content.entity.FlashGrenadeEntity;
import org.agmas.noellesroles.init.ModEntities;

/**
 * 爆闪：持有者死亡时像闪光弹一样爆闪（只影响附近玩家）。
 *
 * <p>完全复用变形者假人 {@code MorphlingKnifeDummyEntity#burstIntoFlash} 的口径：
 * 在死亡点上方 0.5 格生成一颗 {@link FlashGrenadeEntity} 并给一个向下的初速，
 * 由它自己落到方块上触发上游原版闪光逻辑（半径 8 格 / 30° 视锥 / 视线遮挡 /
 * RAID_OMEN 80t 白屏）。不自己实现视线与范围判定。
 *
 * <p>边界：死亡点下方没有方块（虚空/水面）时可能不触发命中——与假人行为一致，不额外补偿。
 */
public final class FlashDeathHandler {

    private FlashDeathHandler() {}

    public static void register() {
        OnPlayerDeath.EVENT.register(FlashDeathHandler::onPlayerDeath);
    }

    private static void onPlayerDeath(Player player, ResourceLocation deathReason) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        if (!ModifierUtil.has(serverPlayer, CowboyModifiers.FLASH_DEATH)) return;
        if (!(serverPlayer.level() instanceof ServerLevel level)) return;

        FlashGrenadeEntity flash = new FlashGrenadeEntity(ModEntities.FLASH_GRENADE, level);
        flash.setOwner(serverPlayer);
        flash.setPos(serverPlayer.getX(), serverPlayer.getY() + 0.5D, serverPlayer.getZ());
        flash.setDeltaMovement(0.0D, -0.2D, 0.0D);
        level.addFreshEntity(flash);
    }
}
