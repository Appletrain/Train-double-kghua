package com.cowboymod.mixin;

import com.cowboymod.actor.ActorHandler;
import com.cowboymod.actor.item.ActorItems;
import io.wifi.starrailexpress.network.original.GunShootPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 玩具枪 50% 掉落（09-01，09-01 晚修复）：演员用玩具枪击中别人时，射击者自己的玩具枪有 50% 概率掉落。
 * 修复要点（用户反馈「不要阻拦这一次击中」）：
 * - 掉落必须发生在基座命中流程【完整执行之后】（RETURN 注入），不能像旧版在 HEAD 清空主手——
 *   基座 receive 从主手读物品判定 GUNS 标签，主手被清空 → 玩具枪被判定为"非枪" → 跳过击杀分支
 *   → 对方明明被击中却不会死，等于这次击中被掉落吞掉了。
 * - HEAD 只做命中判定（玩具枪 + 非冷却 + 目标是 900 格内玩家），RETURN 时据此决定是否掉落；
 *   命中由基座正常处理（玩具枪经我方 cooldown_guns 标签在 GUNS 内，走击杀路径，对方被击中/死亡）。
 * - 演员绑定的观众不计「别人」（演员不能主动杀观众，对观众的命中无效，不掉枪）。
 * 射空/打马不掉落（HEAD 判定失败）。
 */
@Mixin(GunShootPayload.Receiver.class)
public class ActorRevolverDropMixin {

    /** HEAD 判定的本次射击是否有效命中玩家；receive 在服务器主线程串行执行，ThreadLocal 防跨包残留 */
    private static final ThreadLocal<Boolean> HIT = new ThreadLocal<>();

    @Inject(method = "receive(Lio/wifi/starrailexpress/network/original/GunShootPayload;Lnet/fabricmc/fabric/api/networking/v1/ServerPlayNetworking$Context;)V",
            at = @At("HEAD"))
    private void judgeActorRevolverHit(GunShootPayload payload, ServerPlayNetworking.Context context, CallbackInfo ci) {
        HIT.set(false);
        ServerPlayer shooter = context.player();
        if (shooter == null) return;
        ItemStack hand = shooter.getMainHandItem();
        if (!hand.is(ActorItems.ACTOR_REVOLVER)) return;
        // 冷却中的包不处理（基座 receive 里也是先查冷却；客户端正常不会发，防御重复触发）
        if (shooter.getCooldowns().isOnCooldown(hand.getItem())) return;
        Entity target = shooter.serverLevel().getEntity(payload.target());
        if (!(target instanceof ServerPlayer victim)) return;
        if (victim.distanceToSqr(shooter) >= 900.0) return;
        HIT.set(true);
    }

    @Inject(method = "receive(Lio/wifi/starrailexpress/network/original/GunShootPayload;Lnet/fabricmc/fabric/api/networking/v1/ServerPlayNetworking$Context;)V",
            at = @At("RETURN"))
    private void onActorRevolverHitDone(GunShootPayload payload, ServerPlayNetworking.Context context, CallbackInfo ci) {
        if (HIT.get() != Boolean.TRUE) return;
        HIT.remove();
        ServerPlayer shooter = context.player();
        if (shooter == null) return;
        ItemStack hand = shooter.getMainHandItem();
        if (!hand.is(ActorItems.ACTOR_REVOLVER)) return; // 防御：基座流程不改主手，掉枪只对玩具枪
        Entity target = shooter.serverLevel().getEntity(payload.target());
        if (target instanceof ServerPlayer victim
                && ActorHandler.getAudienceUuid() != null
                && ActorHandler.getAudienceUuid().equals(victim.getUUID())) return; // 观众无效命中不掉枪

        // 击中别人 → 50% 概率掉落（射击者自己的玩具枪，原栈保留自定义名/介绍）
        if (shooter.getRandom().nextFloat() < 0.5F) {
            shooter.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            ItemEntity drop = shooter.drop(hand, false, false);
            if (drop != null) {
                drop.setPickUpDelay(10);
                drop.setThrower(shooter);
            }
        }
    }
}
