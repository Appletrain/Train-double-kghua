package com.cowboymod.mixin.client;

import com.cowboymod.knife.YiyiHolyBlade;
import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.YiyiHolyBladeAnim;
import com.cowboymod.knife.client.YiyiHolyBladeThirdPerson;
import com.cowboymod.knife.client.YiyiKnifeRenderer;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第三人称：主手是一一圣刃时，把作者烘焙骨架两条手臂的旋转写进原版 {@link PlayerModel}（3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃跟一一圣刃的动作也跟刚刚制作球棒一样第三人称可见」。
 * 一一圣刃是<b>双手</b>握棒，作者骨架自带 {@code Right_Arm} / {@code Left_Arm}，两条都绑；
 * 一一刃的左手不动（见 {@link YiyiBladeArmMixin}）。
 *
 * <p>旋转映射与 {@link KgSwordArmMixin} 逐字相同：{@code xRot = −rx}、{@code yRot = −ry}、
 * {@code zRot = +rz}。一一圣刃<b>没有</b>动作开关，恒定接管。
 */
@Mixin(PlayerModel.class)
public abstract class YiyiHolyBladeArmMixin {

    @Unique private static final float[] cowboy$yiyiHolyBladeRot = new float[3];
    @Unique private static final double[] cowboy$yiyiHolyBladeScratch = new double[3];

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$yiyiHolyBladeArms(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                          float ageInTicks, float netHeadYaw, float headPitch,
                                          CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!YiyiHolyBladeThirdPerson.enabled) return;
        if (!YiyiHolyBlade.isYiyiHolyBlade(player.getMainHandItem())) return;

        float partialTick = ageInTicks - player.tickCount;
        YiyiHolyBladeAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(YiyiHolyBladeAnim.model(player));
        if (model.isEmpty()) return;
        Clip clip = YiyiHolyBladeAnim.clip(player, partialTick);
        if (clip == null) return;

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        cowboy$yiyiHolyBladeApply(self.rightArm, self.rightSleeve, model, "Right_Arm", clip.time());
        cowboy$yiyiHolyBladeApply(self.leftArm, self.leftSleeve, model, "Left_Arm", clip.time());
    }

    @Unique
    private static void cowboy$yiyiHolyBladeApply(ModelPart arm, ModelPart sleeve,
                              NpcModelData.Model model, String boneName, float t) {
        int id = YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0) return;
        cowboy$yiyiHolyBladeRot[0] = 0F;
        cowboy$yiyiHolyBladeRot[1] = 0F;
        cowboy$yiyiHolyBladeRot[2] = 0F;
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), t, cowboy$yiyiHolyBladeRot, cowboy$yiyiHolyBladeScratch);
        NpcModelData.Bone bone = model.bones()[id];
        cowboy$yiyiHolyBladeRot[0] += bone.staticRotX();
        cowboy$yiyiHolyBladeRot[1] += bone.staticRotY();
        cowboy$yiyiHolyBladeRot[2] += bone.staticRotZ();

        float x = -(float) Math.toRadians(cowboy$yiyiHolyBladeRot[0]);
        float y = -(float) Math.toRadians(cowboy$yiyiHolyBladeRot[1]);
        float z = (float) Math.toRadians(cowboy$yiyiHolyBladeRot[2]);
        arm.xRot = x;
        arm.yRot = y;
        arm.zRot = z;
        if (sleeve != null) {
            sleeve.xRot = x;
            sleeve.yRot = y;
            sleeve.zRot = z;
        }
    }
}
