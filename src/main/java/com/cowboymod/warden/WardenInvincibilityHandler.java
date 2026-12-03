package com.cowboymod.warden;

import io.wifi.starrailexpress.event.AllowPlayerDeath;
import io.wifi.starrailexpress.event.AllowPlayerDeathWithKiller;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 600 愤怒以上无敌（3.4.9 起取代旧「临时护盾」）。
 *
 * <p>两个层面同时生效，愤怒跌破 600 后下一次攻击才会致死：
 * <ul>
 *   <li>{@link ServerLivingEntityEvents#ALLOW_DAMAGE}：只<b>取消常规伤害</b>（不扣血），
 *       <b>不扣愤怒</b>。3.4.40 修复：原来每次原版伤害事件都扣愤怒，导致红美铃/保安
 *       这种「点 N 下才算一次攻击」的角色每一下、甚至杀手空挥菜刀都扣盾；
 *       列车机制里护盾只在<b>一次真正的攻击</b>（SRE 的即死判定）命中时消耗一层。</li>
 *   <li>{@link OnPlayerKilledPlayer}：SRE 的枪械/刀具/手雷/角色技能全部走
 *       {@code GameUtils.killPlayer → GameMode.killPlayer} 即死判定；该事件在 SRE 的
 *       死亡门（{@link AllowPlayerDeath}）之前发出，每次攻击恰好一次，是扣愤怒的唯一入口。
 *       被扣的这一层就是「护盾挡住一次攻击」：≥900 时 -300，600~899 时 -450。</li>
 *   <li>SRE 的 {@link AllowPlayerDeath} 两个事件：兜底拦截即死判定；
 *       SRE 的强制死亡（forceDeath，如回合结束）不受影响。</li>
 * </ul>
 *
 * <p>「破防那一击不死」：扣愤怒后可能已经跌破 600，但本次致死判定仍按
 * 「命中前处于无敌」处理（{@link #HIT_TICK} 记录本 tick 的受击），下一击才会死亡。
 */
public final class WardenInvincibilityHandler {
    private WardenInvincibilityHandler() {}

    /** 本 tick 已经按无敌档扣过愤怒的玩家；同时用于「破防那一击免死」。 */
    private static final Map<UUID, Long> HIT_TICK = new ConcurrentHashMap<>();

    public static void register() {
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!isInvincible(entity)) return true;
            // 3.4.40：这里只挡伤害，不扣愤怒。
            // 红美铃前 4 拳、保安第 1 棒这类「连击计数」只是原版 1 点伤害，不是真正的攻击；
            // 空挥菜刀/环境伤害同样会经过这里。扣愤怒统一放到下面的 SRE 即死判定入口。
            return false;
        });

        // SRE 4.3.0：GameMode.killPlayer 内先发 OnPlayerKilledPlayer(victim, killer, reason)，
        // 再走 AllowPlayerDeath / AllowPlayerDeathWithKiller。枪械即死只经过这里。
        OnPlayerKilledPlayer.EVENT.register((victim, killer, reason) -> {
            if (victim != null && isInvincible(victim)) noteHitAndDeduct(victim);
        });

        AllowPlayerDeath.EVENT.register((player, deathReason) -> !denyDeath(player));
        AllowPlayerDeathWithKiller.EVENT.register((player, killer, deathReason) -> !denyDeath(player));
    }

    /**
     * 同一 tick 内 ALLOW_DAMAGE 与 OnPlayerKilledPlayer 可能同时命中同一次攻击，
     * 只扣一次；记录本身也是「本 tick 受击过」的凭据。
     */
    private static void noteHitAndDeduct(ServerPlayer player) {
        long tick = player.serverLevel().getGameTime();
        Long last = HIT_TICK.put(player.getUUID(), tick);
        if (last != null && last == tick) return;
        deductAnger(player);
    }

    private static void deductAnger(ServerPlayer player) {
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return;
        // 分档扣愤怒：900 及以上 -300；600~899 -450（用户 2026-10-20 口径）。
        double loss = comp.getAnger() >= WardenConstants.ANGER_HIT_TIER
                ? WardenConstants.ANGER_HIT_LOSS_HIGH
                : WardenConstants.ANGER_HIT_LOSS_MID;
        comp.setAnger(Math.max(0.0D, comp.getAnger() - loss));
        // 跌破 600 时立即撤掉速度 II（无敌本身是派生状态，下一 tick 即时生效）。
        WardenAngerService.applyTierEffects(player, comp);
    }

    /**
     * 本次致死判定是否应该被拦截：
     * 当前仍 ≥600 无敌，或者本 tick 刚被打过（扣愤怒后跌破 600 的那一击）。
     */
    private static boolean denyDeath(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) return false;
        if (isInvincible(serverPlayer)) return true;
        Long tick = HIT_TICK.get(serverPlayer.getUUID());
        return tick != null && tick == serverPlayer.serverLevel().getGameTime();
    }

    private static boolean isInvincible(LivingEntity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        if (!WardenRuntime.isWarden(player)) return false;
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        return comp != null && comp.isInvincible();
    }

    /** 玩家断线：清掉受击记录，避免 UUID 长期残留。 */
    public static void clearPlayer(UUID uuid) {
        if (uuid != null) HIT_TICK.remove(uuid);
    }
}
