package com.cowboymod.warden;

import io.wifi.starrailexpress.contract.match.PlayerParticipation;
import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.network.WardenAnimNet;
import com.cowboymod.warden.network.WardenAnimPayload;
import com.cowboymod.warden.network.WardenArmAttackPayload;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.game.GameUtils;
import io.wifi.starrailexpress.index.TMMSounds;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import org.agmas.noellesroles.init.ModEffects;

/**
 * 手臂攻击的服务端结算：与 KnifeStabPayload.Receiver 逐项对齐。
 *
 * - <b>任何人都能攻击</b>（3.4.35 用户口径）：只要手里是这把手臂——监守者本体（普通形态/
 *   特殊形态都行）或其他玩家捡到——都走同一条结算，不再要求持有者是监守者；
 * - CD 在解析目标之前设置：空挥也进 CD（用户口径）；
 * - CD 时长：非监守者固定 15s（300t，用户 2026-10-21「cd还是15s」）；监守者本人仍按
 *   当前愤怒档位 15/10/7/7/3s；
 * - 客户端射线 4.0 格，服务端只接受 3.0 格以内（刀同款）；
 * - role.onUseKnifeHit 否决时不杀人（但 CD 已消耗）；
 * - 死亡走 GameUtils.killPlayer(..., KNIFE)，刀刺音在死者处播放。
 */
public final class WardenArmAttackHandler {
    private WardenArmAttackHandler() {}

    public static void handle(ServerPlayer player, WardenArmAttackPayload payload) {
        if (player == null || !player.isAlive() || player.isSpectator()) return;
        SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(player.serverLevel()).orElse(null);
        if (game == null || !game.isRunning()) return;
        if (WesternCowboyComponent.isSafeTime(player)) return;
        if (player.hasEffect(ModEffects.USED_BANED)) return;
        InteractionHand hand = payload.hand() == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        if (!player.getItemInHand(hand).is(WardenItems.WARDEN_ARM)) return;

        WardenPlayerComponent comp = WardenPlayerComponent.get(player);
        long now = player.level().getGameTime();
        long left = comp.getArmAttackReadyAt() - now;
        if (left > 0L) {
            player.displayClientMessage(
                    Component.translatable("message.western_cowboy.warden.cooldown", (left + 19L) / 20L), true);
            return;
        }
        // 空挥也进冷却（用户口径；左右手共用这一个 armAttackReadyAt，故两边同 CD）。
        // 非监守者（别人捡到手臂）固定 15s；监守者本人按愤怒档位缩短。
        int cdTicks = WardenRuntime.isWarden(player)
                ? WardenConstants.armCooldownTicks(comp.getAnger())
                : 300;
        comp.setArmAttackReadyAt(now + cdTicks);
        // 原版物品冷却（与杀手刀同款）：服务端 ServerItemCooldowns.addCooldown 会同步
        // ClientboundCooldownPacket，快捷栏/物品栏立刻显示扫盘与剩余秒数；按 Item 记，双手共用。
        player.getCooldowns().addCooldown(WardenItems.WARDEN_ARM, cdTicks);

        // CD 通过才广播动画：CD 期间的点击不会播放（服务端权威）
        WardenAnimNet.broadcast(player, WardenAnimPayload.KIND_ATTACK);

        player.swing(hand, true);
        WardenSoundLedger.markSwing(player);

        // 原版监守者抬手攻击音效：每次通过 CD 的挥击都播放（命中/空挥都有反馈）
        player.serverLevel().playSound(null, player.blockPosition(),
                SoundEvents.WARDEN_ATTACK_IMPACT, SoundSource.PLAYERS, 1.5F, 1.0F);

        if (payload.targetId() < 0) return;
        if (!(player.serverLevel().getEntity(payload.targetId()) instanceof ServerPlayer target)) return;
        if (target == player || !target.isAlive() || target.isSpectator()) return;
        if (!PlayerParticipation.isActive(target)) return;
        if (target.distanceTo(player) > 3.0D) return;
        if (!player.hasLineOfSight(target)) return;

        // 3.4.36：这一下已经「击中」——不管后面死亡门是否放行、是否真的击杀，
        // 只要监守者愤怒 ≥600 就扣 75（非监守者持有者由 WardenHitAngerService 内部忽略）。
        WardenHitAngerService.onHit(player, target);

        SRERole role = game.getRole(player);
        if (role != null && !role.onUseKnifeHit(player, target)) return;

        GameUtils.killPlayer(target, true, player, GameConstants.DeathReasons.KNIFE);
        target.playSound(TMMSounds.ITEM_KNIFE_STAB, 1.0F, 1.0F);
    }
}
