package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenClient;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 幽匿尖啸体只有放置者本人可见（方案 §14.3）。
 * BlockDisplay 不走 isInvisible，必须在 DisplayRenderer 层过滤。
 */
@Mixin(DisplayRenderer.class)
public abstract class WardenShriekerRenderMixin {
    @Inject(method = "render(Lnet/minecraft/world/entity/Display;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true)
    private void warden$hideShrieker(Display display, float yaw, float partialTick,
                                     PoseStack poseStack, MultiBufferSource buffer, int light,
                                     CallbackInfo ci) {
        if (WardenClient.isWardenShrieker(display)
                && !(WardenClient.isWardenView() && WardenClient.isOwnShrieker(display))) {
            ci.cancel();
        }
    }
}
