package com.cowboymod.mixin.client;

import com.cowboymod.warden.WardenItems;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 手持监守者手臂时手臂自然下垂（3.3.5，用户口径）。
 *
 * <p>原版 {@code ArmPose.ITEM} 会把手臂 xRot 改成 {@code xRot * 0.5F - PI/10}
 * （约 18° 前抬）。用户要求「跟没拿东西一样自然下垂」→ 对拿手臂的那只手
 * 直接返回 {@code EMPTY}，保留空手的默认摆臂/飘动。
 *
 * <p>只影响姿态选择；右键攻击动画在 {@code PlayerModel.setupAnim} TAIL 覆盖两臂旋转，
 * 仍然优先。
 */
@Mixin(PlayerRenderer.class)
public abstract class WardenArmPoseMixin {

    @Inject(method = "getArmPose(Lnet/minecraft/client/player/AbstractClientPlayer;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/client/model/HumanoidModel$ArmPose;",
            at = @At("HEAD"), cancellable = true)
    private static void warden$naturalArmPose(AbstractClientPlayer player, InteractionHand hand,
                                              CallbackInfoReturnable<HumanoidModel.ArmPose> cir) {
        if (player != null && player.getItemInHand(hand).is(WardenItems.WARDEN_ARM)) {
            cir.setReturnValue(HumanoidModel.ArmPose.EMPTY);
        }
    }
}
