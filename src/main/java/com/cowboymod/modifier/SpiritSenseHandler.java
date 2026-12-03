package com.cowboymod.modifier;

import io.wifi.starrailexpress.event.OnPlayerUsedSkill;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 灵闻：全场任意玩家成功释放技能时，持有者在物品栏上方看到「感觉到了能量」。
 *
 * <p><b>三个信号都接，按施法者 2 tick 去重</b>（同一次施法可能同时触发多个信号）：
 * <ul>
 *   <li>{@code io.wifi.starrailexpress.event.OnRoleSkillUse.AFTER}（统一 RoleSkill）</li>
 *   <li>{@code org.agmas.noellesroles.events.OnRoleSkillUse.AFTER}（noellesroles 自己的技能）</li>
 *   <li>{@code OnPlayerUsedSkill}（30+ 个角色组件施法时直接调用；<b>监听器必须返回 false</b>，
 *       返回 true 会截断该事件链）</li>
 * </ul>
 *
 * <p>冷却失败不会触发（三个信号都在"成功释放"之后）；被动技能不触发；默认不提示自己施法。
 */
public final class SpiritSenseHandler {

    /** 同一次施法多信号去重窗口（tick）。 */
    private static final long DEDUP_TICKS = 2L;

    private static final Map<UUID, Long> LAST_NOTIFY = new HashMap<>();

    private static final String MESSAGE = "感觉到了能量";

    private SpiritSenseHandler() {}

    public static void register() {
        io.wifi.starrailexpress.event.OnRoleSkillUse.AFTER.register((player, role) -> {
            if (player instanceof ServerPlayer serverPlayer) notifyCaster(serverPlayer);
            return true; // 绝不能截断
        });

        org.agmas.noellesroles.events.OnRoleSkillUse.AFTER.register((player, role) -> {
            notifyCaster(player);
            return true;
        });

        OnPlayerUsedSkill.EVENT.register(player -> {
            notifyCaster(player);
            return false; // 该事件返回 true 会截断后续监听器
        });
    }

    /** 每局开始/结束时由 {@link ModifierLifecycle} 调用。 */
    public static void clearAll() {
        LAST_NOTIFY.clear();
    }

    private static void notifyCaster(ServerPlayer caster) {
        if (caster == null || caster.level() == null) return;

        long now = caster.level().getGameTime();
        Long last = LAST_NOTIFY.put(caster.getUUID(), now);
        if (last != null && now - last <= DEDUP_TICKS) return;

        for (ServerPlayer witness : caster.serverLevel().players()) {
            if (witness == caster) continue;
            if (!ModifierUtil.has(witness, CowboyModifiers.SPIRIT_SENSE)) continue;
            if (!ModifierUtil.isAlive(witness)) continue;
            witness.displayClientMessage(Component.literal(MESSAGE), true);
        }
    }
}
