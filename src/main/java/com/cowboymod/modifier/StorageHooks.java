package com.cowboymod.modifier;

import com.cowboymod.WesternCowboyComponent;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayer;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayerIdentifier;
import io.wifi.starrailexpress.event.OnRoleSkillUse;
import io.wifi.starrailexpress.game.GameUtils;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.content.item.PassbookItem;
import org.agmas.noellesroles.game.roles.neutral.pelican.PelicanManager;
import org.agmas.noellesroles.game.roles.neutral.thief.ThiefPlayerComponent;
import org.agmas.noellesroles.init.ModEffects;
import org.agmas.noellesroles.role.ModRoles;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 储能修饰符的外部转移守卫，全部走上游/公共事件，不再使用 Mixin：
 * <ul>
 *   <li>小偷：{@code OnRoleSkillUse.BEFORE}（小偷偷钱模式命中储能目标时取消技能 + 专属提示）；</li>
 *   <li>强盗：{@code OnPlayerKilledPlayer} 到 {@code OnPlayerKilledPlayerIdentifier} 之间临时把
 *       受害者余额读成 0，让上游强盗分钱逻辑自然跳过，事件末尾恢复真实余额；</li>
 *   <li>存折：{@code UseItemCallback.EVENT} 在服务端拦截存入；取出则给强运打跳过标记；</li>
 *   <li>愚者会议：{@code OnRoleSkillUse.BEFORE} 在愚者技能（焦油议会）发动前取消所有决斗。</li>
 * </ul>
 */
public final class StorageHooks {

    private static final double THIEF_LOOK_DISTANCE = 4.0D;
    private static final double THIEF_LOOK_DOT = 0.85D;
    private static final String PASSBOOK_BALANCE_TAG = "balance";

    /** 强盗击杀事件期间被临时隐藏余额的受害者。 */
    private static final Map<UUID, Integer> HIDDEN_BANDIT_BALANCE = new ConcurrentHashMap<>();

    private StorageHooks() {}

    public static void register() {
        UseItemCallback.EVENT.register(StorageHooks::onUseItem);
        OnRoleSkillUse.BEFORE.register(StorageHooks::beforeRoleSkill);
        OnPlayerKilledPlayer.EVENT.register(StorageHooks::beforeKilled);
        OnPlayerKilledPlayerIdentifier.EVENT.register(StorageHooks::afterKilled);
        ServerTickEvents.END_SERVER_TICK.register(StorageHooks::tickServer);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> clear());
        ServerLifecycleEvents.SERVER_STARTED.register(server -> clear());
    }

    private static void clear() {
        HIDDEN_BANDIT_BALANCE.clear();
    }

    /** 兜底：事件链异常中断时，下一 tick 恢复被临时隐藏的余额。 */
    private static void tickServer(MinecraftServer server) {
        if (server == null || HIDDEN_BANDIT_BALANCE.isEmpty()) return;
        for (UUID uuid : new java.util.ArrayList<>(HIDDEN_BANDIT_BALANCE.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(uuid);
            if (player == null) {
                HIDDEN_BANDIT_BALANCE.remove(uuid);
                continue;
            }
            restoreBalance(player);
        }
    }

    // ===== 存折 =====

    private static InteractionResultHolder<ItemStack> onUseItem(Player player, Level level, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(stack.getItem() instanceof PassbookItem)) return InteractionResultHolder.pass(stack);
        if (level.isClientSide || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.pass(stack);
        }
        int stored = storedBalance(stack);
        if (stored > 0) {
            // 取出以前存进去的钱，不算“新获得”，不该吃强运 15%
            FortuneHandler.skipNextGain(serverPlayer);
            return InteractionResultHolder.pass(stack);
        }
        if (StorageGuard.isStored(serverPlayer)) {
            ModifierUtil.actionBar(serverPlayer, "§b金币已被储存，无法放入存折");
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 1.0F, 1.0F);
            return InteractionResultHolder.success(stack);
        }
        return InteractionResultHolder.pass(stack);
    }

    private static int storedBalance(ItemStack stack) {
        CustomData customData = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = customData.copyTag();
        return tag.getInt(PASSBOOK_BALANCE_TAG);
    }

    // ===== 技能前置（小偷储能 / 愚者会议取消决斗） =====

    private static boolean beforeRoleSkill(Player player, SRERole role) {
        if (!(player instanceof ServerPlayer serverPlayer)) return true;
        if (role == ModRoles.THE_FOOL) {
            WesternCowboyComponent.cancelAllArenaDuels();
            return true;
        }
        if (role != ModRoles.THIEF) return true;

        // 潜行施放的是模式切换（thief_toggle_mode），不拦截，避免无法切换模式
        if (serverPlayer.isShiftKeyDown()) return true;

        ThiefPlayerComponent thief = ThiefPlayerComponent.KEY.getNullable(serverPlayer);
        if (thief == null || thief.currentMode != ThiefPlayerComponent.MODE_STEAL_MONEY) return true;

        SREGameWorldComponent game = SREGameWorldComponent.KEY.get(serverPlayer.level());
        if (game == null || !game.isRunning() || !game.isSkillAvailable
                || !game.isRole(serverPlayer, ModRoles.THIEF)) return true;
        if (!GameUtils.isPlayerAliveAndSurvival(serverPlayer)
                || serverPlayer.hasEffect(ModEffects.SAFE_TIME)
                || serverPlayer.hasEffect(ModEffects.SKILL_BANED)
                || serverPlayer.hasEffect(ModEffects.SKILL_FREEZED)) return true;
        if (thief.cooldown > 0) return true;

        Player target = findLookedAtPlayer(serverPlayer);
        if (target == null || GameUtils.isPlayerEliminated(target)) return true;
        if (!StorageGuard.isStored(target)) return true;

        ModifierUtil.actionBar(serverPlayer, "§b对方的金币已被储存，偷不到");
        return false;
    }

    /** 与上游 ThiefPlayerComponent#getLookedAtPlayer 同口径（4 格、视线、点积 0.85）。 */
    private static Player findLookedAtPlayer(ServerPlayer player) {
        Vec3 eyePos = player.getEyePosition();
        Vec3 lookVec = player.getLookAngle().normalize();
        Player closest = null;
        double bestDot = -1.0D;
        for (Player other : player.level().players()) {
            if (other == player || !GameUtils.isPlayerAliveAndSurvival(other)
                    || PelicanManager.isStashed(other)) continue;
            if (player.distanceTo(other) > THIEF_LOOK_DISTANCE || !player.hasLineOfSight(other)) continue;
            Vec3 toTarget = other.getBoundingBox().getCenter().subtract(eyePos);
            double lenSqr = toTarget.lengthSqr();
            if (lenSqr < 1.0E-6D) continue;
            double dot = lookVec.dot(toTarget.scale(1.0D / Math.sqrt(lenSqr)));
            if (dot < THIEF_LOOK_DOT) continue;
            if (dot > bestDot) {
                bestDot = dot;
                closest = other;
            }
        }
        return closest;
    }

    // ===== 强盗击杀分钱 =====

    private static void beforeKilled(ServerPlayer victim, ServerPlayer killer,
                                     OnPlayerKilledPlayer.DeathReason reason) {
        if (victim == null || killer == null || victim == killer) return;
        if (!StorageGuard.isStored(victim)) return;
        SREGameWorldComponent game = SREGameWorldComponent.KEY.get(victim.level());
        if (game == null || !game.isRunning() || !game.isRole(killer, ModRoles.BANDIT)) return;
        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.getNullable(victim);
        if (shop == null) return;
        if (HIDDEN_BANDIT_BALANCE.putIfAbsent(victim.getUUID(), shop.balance) == null) {
            // 不调用 sync()：只影响本 tick 服务端强盗分钱的读取，客户端显示保持原样
            shop.balance = 0;
        }
    }

    private static void afterKilled(ServerPlayer victim, ServerPlayer killer, ResourceLocation reason) {
        if (victim != null) restoreBalance(victim);
    }

    private static void restoreBalance(ServerPlayer victim) {
        Integer old = HIDDEN_BANDIT_BALANCE.remove(victim.getUUID());
        if (old == null) return;
        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.getNullable(victim);
        if (shop != null) shop.balance = old;
    }
}
