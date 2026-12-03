package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 发光判定（方案 §8.3 + 2026-10-19 用户补充）。
 *
 * <ol>
 *   <li><b>小范围轮廓</b>：身体完全隐藏（未显形）时 bodyVisible=false + glowing=true，
 *       {@code LivingEntityRenderer.getRenderType} 返回 {@code RenderType.outline}，
 *       声音停止 3s 内只画轮廓。</li>
 *   <li><b>技能显形发光</b>：身体可见时 glowing=true，原版会让
 *       {@code LevelRenderer} 用 {@code OutlineBufferSource} 渲染该实体；
 *       {@code RenderType.entityTranslucent(texture).outline()} 自带 outline 变体，
 *       于是「正常身体 + 轮廓」同时画出来（与小范围轮廓同一条已验证的管线）。</li>
 * </ol>
 */
@Mixin(Minecraft.class)
public abstract class WardenGlowMixin {
    @Inject(method = "shouldEntityAppearGlowing", at = @At("RETURN"), cancellable = true)
    private void warden$glow(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (entity instanceof AbstractClientPlayer player
                && (WardenClient.shouldSmallOutline(player) || WardenClient.shouldBodyGlow(player))) {
            cir.setReturnValue(true);
        }
    }
}
