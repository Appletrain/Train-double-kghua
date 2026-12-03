package com.cowboymod.warden;

import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「击中玩家 → 扣 75 愤怒」（3.4.36 用户口径；3.4.37 调高门槛到 900）。
 *
 * <p>规则：愤怒 <b>≥900</b> 的监守者只要<b>击中</b>玩家就扣 75，<b>不论这一下是否造成击杀</b>；
 * 600~900 之间打人不掉怒；没击中（空挥、射偏、被死亡门完全拦掉且没有伤害事件）不扣。
 *
 * <p>命中信号有两个来源，互补覆盖 SRE 的两条结算链：
 * <ul>
 *   <li>{@code ServerLivingEntityEvents.AFTER_DAMAGE}：普通伤害（拳、弓、爆炸等）真正落到
 *       玩家身上时触发——打掉血但没打死也扣；</li>
 *   <li>{@code OnPlayerKilledPlayer}：枪械/刀具/手臂即死走
 *       {@code GameUtils.killPlayer → GameMode.killPlayer}，不经过原版 {@code hurt}，
 *       只有这个事件可靠；它在 SRE 的死亡门之前发出，所以「击杀被角色规则否决」也算命中。</li>
 * </ul>
 *
 * <p>去重：同一次攻击可能在同一 tick 里同时触发「伤害事件 + 即死事件」（例如近战把血打空），
 * 按（监守者, 受害者, tick）只扣一次；不同受害者分别扣（多目标命中按命中人数算）。
 * 监守者愤怒在扣之前已经低于 900 时不再扣（与「900 怒以上才触发该机制」一致）。
 */
public final class WardenHitAngerService {
    private WardenHitAngerService() {}

    /** 每位监守者最近一次命中的（受害者, tick）。 */
    private record Hit(UUID victim, long tick) {}

    private static final Map<UUID, Hit> LAST_HIT = new ConcurrentHashMap<>();

    /**
     * 记录一次「监守者击中玩家」。非监守者、自伤、愤怒 <900、同 tick 重复信号都会被忽略。
     */
    public static void onHit(ServerPlayer warden, ServerPlayer victim) {
        if (warden == null || victim == null || warden == victim) return;
        if (!WardenRuntime.isWarden(warden)) return;
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(warden);
        // 3.4.37 用户口径：600~900 之间打人不掉怒；只有 ≥900 命中才扣 75。
        if (comp == null || comp.getAnger() < WardenConstants.ANGER_HIT_TIER) return;

        long tick = warden.serverLevel().getGameTime();
        Hit last = LAST_HIT.get(warden.getUUID());
        if (last != null && last.tick() == tick && last.victim().equals(victim.getUUID())) return;
        LAST_HIT.put(warden.getUUID(), new Hit(victim.getUUID(), tick));

        comp.setAnger(Math.max(0.0D, comp.getAnger() - WardenConstants.HIT_ANGER_LOSS));
        WardenAngerService.applyTierEffects(warden, comp);
    }

    /** 监守者断线/换局：清掉命中记录，避免 UUID 残留。 */
    public static void clear(UUID warden) {
        if (warden != null) LAST_HIT.remove(warden);
    }
}
