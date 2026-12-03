package com.cowboymod.mixin.client;

import com.cowboymod.warden.WardenArmForm;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第一人称：特殊形态的手臂不再出现在手部（3.4.29）。
 *
 * <p>用户口径：特殊形态是「悬浮在玩家旁边」的独立模型，不是手持物品。
 * 第一人称的 {@code ItemInHandRenderer.renderArmWithItem} 每只手各调一次，
 * 这里直接取消；第三人称那份由 {@code ItemInHandLayerMixin} 取消，
 * 悬浮拳本体由 {@code WardenFistRenderer} 绘制（第一人称下看不到自己旁边的模型，
 * 这是「悬浮在身旁」的固有观感）。
 */
@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererMixin {

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void warden$hideSpecialArmViewModel(AbstractClientPlayer player, float partialTick,
                                                float pitch, InteractionHand hand,
                                                float swingProgress, ItemStack stack,
                                                float equippedProgress, PoseStack poseStack,
                                                MultiBufferSource buffer, int packedLight,
                                                CallbackInfo ci) {
        if (WardenArmForm.isSpecialStack(stack)) {
            ci.cancel();
        }
    }
}
