package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenAnimClient;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 监守者手臂右键攻击动画（3.3.4，用户口径：只套手臂旋转）。
 *
 * <p>源模型 {@code 监守者手臂攻击.bbmodel} 只给两条手臂做了 rot.x 关键帧
 * （0° → 127.5° → 0°，0.54167s），身体/腿/手持物保持原版。
 * Blockbench 正 X 为「向前抬」，原版 {@code HumanoidModel} 正 xRot 为「向后摆」
 * → {@code xRot = −radians(bbX)}。y/z 置 0（源模型该两轴关键帧全为 0）。
 *
 * <p>在 {@code setupAnim} TAIL 覆盖：晚于原版持物/挥臂姿态，早于 renderToBuffer；
 * 袖子显式同步（PlayerModel 在原版 setupAnim 里 copyFrom 手臂，TAIL 覆盖后需重设）。
 * 攻击由服务端 CD 校验通过后广播，CD 期间的点击不会触发本动画。
 */
@Mixin(PlayerModel.class)
public abstract class WardenArmAnimMixin {

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void warden$attackArm(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                  float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        // 特殊形态（3.4.29）：手不抬了——手臂悬浮在玩家旁边，挥击动画由
        // WardenFistRenderer 用烘焙模型的上勾拳播放；原版双臂保持常态。
        if (com.cowboymod.warden.WardenArmForm.hasSpecialArm(player)) return;
        Float deg = WardenAnimClient.attackArmDeg(player, ageInTicks);
        if (deg == null) return;

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        float xRot = -(float) Math.toRadians(deg);
        self.rightArm.xRot = xRot;
        self.leftArm.xRot = xRot;
        self.rightArm.yRot = 0F;
        self.leftArm.yRot = 0F;
        self.rightArm.zRot = 0F;
        self.leftArm.zRot = 0F;
        self.rightSleeve.xRot = xRot;
        self.leftSleeve.xRot = xRot;
        self.rightSleeve.yRot = 0F;
        self.leftSleeve.yRot = 0F;
        self.rightSleeve.zRot = 0F;
        self.leftSleeve.zRot = 0F;
    }
}
