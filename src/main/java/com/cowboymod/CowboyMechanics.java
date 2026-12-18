package com.cowboymod;

import com.cowboymod.warden.shop.ArmShopEntry;
import com.cowboymod.warden.shop.DarknessShopEntry;
import com.cowboymod.warden.shop.RageShopEntry;
import com.cowboymod.warden.shop.ShriekerShopEntry;
import com.cowboymod.warden.shop.SonicBombShopEntry;
import io.wifi.starrailexpress.api.TMMRoles;
import io.wifi.starrailexpress.contract.combat.ItemCooldownModifierApi;
import io.wifi.starrailexpress.contract.combat.PlayerEliminationEvents;
import io.wifi.starrailexpress.contract.combat.WeaponCombatEvents;
import io.wifi.starrailexpress.contract.combat.WeaponCombatEvents.*;
import io.wifi.starrailexpress.contract.economy.EconomyEvents;
import io.wifi.starrailexpress.contract.match.GameLifecycleEvents;
import io.wifi.starrailexpress.contract.role.RoleCatalogBridgeSpi;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.index.tag.TMMItemTags;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import xiao.hua.init.HuaItems;

/** All game state, arena and inventory mutations run on the logical server. */
final class CowboyMechanics {
    private CowboyMechanics() {}

    static void register() {
        RoleCatalogBridgeSpi.registerLegacyPath("actor", TMMRoles.CIVILIAN.identifier());
        RoleCatalogBridgeSpi.registerLegacyPath("yidi", TMMRoles.CIVILIAN.identifier());
        GameLifecycleEvents.ALLOW_MEETING_START.register((world, reporter) -> {
            leaveArenas();
            return true;
        });
        GameLifecycleEvents.BEFORE_REFUGEE_SNAPSHOT.register(world -> leaveArenas());
        PlayerEliminationEvents.GAMBLER_DECISION.register(new PlayerEliminationEvents.DeathDecision() {
            public void before(ServerPlayer victim, ResourceLocation reason) {
                WesternCowboyComponent.onGamblerDuelDeath(victim, reason);
            }
            public void after(ServerPlayer victim, boolean died) {
                WesternCowboyComponent.finishGamblerDuelDeath(victim, died);
            }
        });
        WeaponCombatEvents.BEFORE_GUN_FIRE.register(WeaponCombatEvents.PHASE_ROLE_MECHANIC, CowboyMechanics::onGun);
        WeaponCombatEvents.BEFORE_MELEE_COMBAT.register(WeaponCombatEvents.PHASE_ROLE_MECHANIC, CowboyMechanics::onMelee);
        ItemCooldownModifierApi.KNIFE_COOLDOWN_TARGET.register((player, stack, current) ->
                stack.is(HuaItems.VENGEANCE_KNIFE) ? HuaItems.VENGEANCE_KNIFE : current);
        EconomyEvents.BEFORE_SHOP_PURCHASE.register(EconomyEvents.PHASE_RESTRICTION, (context, current) -> {
            // Reuse each entry's authoritative cooldown and localized failure message before instant effects run.
            if (context.offer() instanceof ShopEntry entry && (entry instanceof ArmShopEntry
                    || entry instanceof DarknessShopEntry || entry instanceof RageShopEntry
                    || entry instanceof ShriekerShopEntry || entry instanceof SonicBombShopEntry)) {
                entry.setFailedMessage(null);
                if (entry.canBuy(context.buyer())) return current;
                if (entry.getFailedMessage() != null) context.buyer().displayClientMessage(entry.getFailedMessage(), true);
                return new EconomyEvents.ShopPurchaseVerdict.Deny(null, true);
            }
            return current;
        });
    }

    private static void leaveArenas() {
        for (var duel : WesternCowboyComponent.getAllActive()) {
            if (duel.isInArena()) duel.cancelDuelForRefugee();
        }
    }

    private static boolean involvesDuel(ServerPlayer attacker, ServerPlayer target) {
        return WesternCowboyComponent.isDuelActive(attacker.getUUID())
                || WesternCowboyComponent.isDuelActive(target.getUUID());
    }

    private static FireVerdict onGun(GunFireContext context, FireVerdict.Proceed current) {
        var shooter = context.shooter();
        if (!(current.resolvedTarget() instanceof ServerPlayer target) || !involvesDuel(shooter, target)) return current;
        if (context.kind() == GunKind.REVOLVER && WesternCowboyComponent.isDuelPairFighting(shooter, target)
                && context.weaponStack().is(TMMItemTags.GUNS)
                && !shooter.getCooldowns().isOnCooldown(context.weaponStack().getItem())
                && shooter.distanceToSqr(target) < 900.0 && shooter.hasLineOfSight(target)) {
            WesternCowboyComponent.onDuelHit(shooter, target);
        }
        // A duel hit resolves the round itself. No normal damage or drop may run afterwards.
        return FireVerdict.Cancel.silentBlock();
    }

    private static StabVerdict onMelee(MeleeCombatContext context, StabVerdict.Proceed current) {
        var attacker = context.attacker();
        var stack = context.weaponStack();
        if (current.resolvedTarget() instanceof ServerPlayer target && involvesDuel(attacker, target)) {
            if (context.actionKind() == MeleeActionKind.KNIFE_STAB
                    && WesternCowboyComponent.isDuelPairFighting(attacker, target)
                    && !stack.isEmpty() && !attacker.getCooldowns().isOnCooldown(stack.getItem())
                    && (stack.is(TMMItems.KNIFE) || stack.getItem().getDescriptionId().contains("knife"))
                    && attacker.distanceTo(target) <= 3.0 && attacker.hasLineOfSight(target)) {
                WesternCowboyComponent.onDuelHit(attacker, target);
            }
            return new StabVerdict.Cancel(false, 0, null);
        }
        if (context.actionKind() != MeleeActionKind.KNIFE_STAB || !stack.is(HuaItems.VENGEANCE_KNIFE)) return current;
        return new StabVerdict.Proceed(current.resolvedTarget(), vengeanceCooldown(attacker.serverLevel().players().size()),
                current.consumeWeaponStack(), current.bypassMeleeImmunity());
    }

    static int vengeanceCooldown(int players) {
        return Math.max(10, Math.round((float) (35 - 5.0 * players / 6))) * 20;
    }
}
