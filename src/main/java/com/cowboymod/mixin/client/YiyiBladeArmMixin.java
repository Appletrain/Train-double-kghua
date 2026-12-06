package com.cowboymod.mixin.client;

import com.cowboymod.knife.YiyiBlade;
import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.YiyiBladeActionClient;
import com.cowboymod.knife.client.YiyiBladeAnim;
import com.cowboymod.knife.client.YiyiBladeThirdPerson;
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
 * 第三人称：主手是一一刃时，把作者烘焙骨架 {@code Right_Arm} 的旋转写进原版
 * {@link PlayerModel}（3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃跟一一圣刃的动作也跟刚刚制作球棒一样第三人称可见，
 * 只不过一一刃的左手没有进行修改，所以左手还是正常手不绑定。」—— 本 mixin <b>只写右臂</b>，
 * 左臂完全交给原版。一一圣刃的双臂版本见 {@link YiyiHolyBladeArmMixin}。
 *
 * <p>旋转映射与 {@link KgSwordArmMixin} 逐字相同（作者骨架 = 原版骨架绕 Y 转 180°）：
 * {@code xRot = −rx}、{@code yRot = −ry}、{@code zRot = +rz}。
 *
 * <p>★ 一一刃独有的「动作开/关」：{@link YiyiBladeActionClient#enabled} 为 false 时
 * 什么都不写，别人看到的就是上游原版持刀姿势。
 */
@Mixin(PlayerModel.class)
public abstract class YiyiBladeArmMixin {

    @Unique private static final float[] cowboy$yiyiBladeRot = new float[3];
    @Unique private static final double[] cowboy$yiyiBladeScratch = new double[3];

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$yiyiBladeArm(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                     float ageInTicks, float netHeadYaw, float headPitch,
                                     CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!YiyiBladeThirdPerson.enabled) return;
        if (!YiyiBlade.isYiyiBlade(player.getMainHandItem())) return;
        if (!YiyiBladeActionClient.enabled(player)) return;

        // 渲染插值 = ageInTicks − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        float partialTick = ageInTicks - player.tickCount;
        YiyiBladeAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(YiyiBladeAnim.model(player));
        if (model.isEmpty()) return;
        Clip clip = YiyiBladeAnim.clip(player, partialTick);
        if (clip == null) return;

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        cowboy$yiyiBladeApply(self.rightArm, self.rightSleeve, model, "Right_Arm", clip.time());
        // 左手不绑（用户明确要求：一一刃的左手没有修改，保持正常手）
    }

    @Unique
    private static void cowboy$yiyiBladeApply(ModelPart arm, ModelPart sleeve,
                              NpcModelData.Model model, String boneName, float t) {
        int id = YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0) return;
        cowboy$yiyiBladeRot[0] = 0F;
        cowboy$yiyiBladeRot[1] = 0F;
        cowboy$yiyiBladeRot[2] = 0F;
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), t, cowboy$yiyiBladeRot, cowboy$yiyiBladeScratch);
        NpcModelData.Bone bone = model.bones()[id];
        cowboy$yiyiBladeRot[0] += bone.staticRotX();
        cowboy$yiyiBladeRot[1] += bone.staticRotY();
        cowboy$yiyiBladeRot[2] += bone.staticRotZ();

        float x = -(float) Math.toRadians(cowboy$yiyiBladeRot[0]);
        float y = -(float) Math.toRadians(cowboy$yiyiBladeRot[1]);
        float z = (float) Math.toRadians(cowboy$yiyiBladeRot[2]);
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
