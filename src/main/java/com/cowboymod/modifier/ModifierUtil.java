package com.cowboymod.modifier;

import io.wifi.starrailexpress.contract.match.PlayerParticipation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.agmas.harpymodloader.component.WorldModifierComponent;
import org.agmas.harpymodloader.modifiers.SREModifier;

/**
 * 修饰符通用工具（2026-11-13 十修饰符批次）。
 *
 * <p><b>所有效果都必须"用时实时查"</b>：上游 {@code WorldModifierComponent#removeModifier}
 * <b>不</b>发 {@code ModifierRemoved} 事件（只有开局赋值流程会发），小脑惩罚每 20t 清空、
 * 变形者/决斗快照复制修饰符也不保证对称——所以任何缓存都只能当加速，不能当真相。
 */
public final class ModifierUtil {

    private ModifierUtil() {}

    /** 玩家当前是否持有该修饰符（客户端同样可用：组件 AutoSync）。 */
    public static boolean has(Player player, SREModifier modifier) {
        if (player == null || modifier == null || player.level() == null) return false;
        WorldModifierComponent component = WorldModifierComponent.getInstance(player.level());
        return component != null && component.isModifier(player.getUUID(), modifier);
    }

    /** 物品栏上方提示（action bar）。 */
    public static void actionBar(Player player, String text) {
        if (player instanceof ServerPlayer serverPlayer) {
            serverPlayer.displayClientMessage(Component.literal(text), true);
        }
    }

    /** 存活且非旁观。 */
    public static boolean isAlive(Player player) {
        return player != null && PlayerParticipation.isActive(player);
    }
}
