package com.cowboymod;

import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.List;

public class WesternCowboyRole extends SRERole {
    private final ResourceLocation roleId;

    public WesternCowboyRole(ResourceLocation id, int color, boolean innocent, boolean canUseKiller,
                              MoodType moodType, int maxSprintTime, boolean gambler) {
        super(id, color, innocent, canUseKiller, moodType, maxSprintTime, gambler);
        this.roleId = id;
    }

    @Override
    public void serverTick(ServerPlayer player) {
        // Duel progression and cooldowns are driven by WesternCowboyComponent.tickServer on END_SERVER_TICK
        // so role switches or disconnects never stall an active duel.
    }

    @Override
    public void onInit(MinecraftServer server, ServerPlayer player) {}

    /**
     * 枪命中回调（SRE 公共角色 API）。牛仔/决斗者这一侧作为射手时，命中同一场决斗的对手
     * 立即结算决斗命中并拦截上游击杀；其它情况原样放行。
     * 对手作为射手的那一侧由决斗死亡拦截（AllowPlayerDeath）+ IsShootBackFire/掉落事件兜底。
     */
    @Override
    public boolean onGunHit(Player killer, Player victim) {
        if (killer instanceof ServerPlayer shooter && victim instanceof ServerPlayer target
                && WesternCowboyComponent.isDuelPairFighting(shooter, target)) {
            WesternCowboyComponent.onDuelHit(shooter, target);
            return false;
        }
        return true;
    }

    /**
     * 刀/近战命中回调（SRE 公共角色 API），口径与原刀命中拦截一致：
     * 同一场决斗的双方之间 3 格内命中立即结算决斗并拦截上游击杀。
     */
    @Override
    public boolean onUseKnifeHit(Player player, Player target) {
        if (player instanceof ServerPlayer stabber && target instanceof ServerPlayer victim
                && WesternCowboyComponent.isDuelPairFighting(stabber, victim)) {
            ItemStack mainHand = stabber.getMainHandItem();
            if (!mainHand.isEmpty()
                    && !stabber.getCooldowns().isOnCooldown(mainHand.getItem())
                    && (mainHand.is(TMMItems.KNIFE) || mainHand.getItem().getDescriptionId().contains("knife"))
                    && stabber.distanceTo(victim) <= 3.0D
                    && stabber.hasLineOfSight(victim)) {
                WesternCowboyComponent.onDuelHit(stabber, victim);
            }
            return false;
        }
        return true;
    }

    /** Duelist has empty shop. Cowboy uses default shop from starrailexpress. */
    public List<io.wifi.starrailexpress.util.ShopEntry> getShopEntries() {
        if (roleId.equals(CowboyMod.KILLER_DUELIST_ID) || roleId.equals(CowboyMod.NEUTRAL_DUELIST_ID)) return List.of();
        return super.getShopEntries();
    }
}
