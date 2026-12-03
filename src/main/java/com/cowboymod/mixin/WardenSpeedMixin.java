package com.cowboymod.mixin;

import com.cowboymod.warden.WardenSpeedService;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 3.4.43：记录外部来源的加速效果，供 {@link WardenSpeedService} 做「叠加」而不是覆盖。
 *
 * <p>原版 {@code addEffect} 对同一效果只保留最高等级，无法在事后区分「玩家原本的加速」
 * 和「监守者档位给的加速」。所以在效果真正进入 {@code activeEffects} 之前（HEAD）记下
 * 外部来源的等级与持续时间；监守者自己的 addEffect 由 {@code internalApply} 标记排除。
 *
 * <p>只关心服务端玩家 + 速度效果，客户端与非玩家实体直接返回。
 */
@Mixin(LivingEntity.class)
public abstract class WardenSpeedMixin {
    @Inject(method = "addEffect(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"))
    private void cowboy$recordExternalSpeed(MobEffectInstance effect, Entity source,
                                            CallbackInfoReturnable<Boolean> cir) {
        if (WardenSpeedService.isInternalApply()) return;
        if (effect == null || effect.getEffect().value() != MobEffects.MOVEMENT_SPEED.value()) return;
        if ((Object) this instanceof ServerPlayer player) {
            WardenSpeedService.recordExternal(player, effect);
        }
    }
}
