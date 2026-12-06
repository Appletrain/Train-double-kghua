package com.cowboymod.mixin.client;

import com.cowboymod.knife.KgSword;
import com.cowboymod.knife.client.KgSwordAnim;
import com.cowboymod.knife.client.KgSwordThirdPerson;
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
 * 第三人称：主手是 K护手剑 时，把作者烘焙骨架里两条手臂的旋转写进原版 {@link PlayerModel}（3.4.86）。
 *
 * <p><b>为什么在 {@code setupAnim} TAIL</b>：晚于原版的手臂姿态（持物 {@code ArmPose}、
 * 挥击、拉弓…），早于渲染层读 {@code translateToHand}——所以剑（见
 * {@link com.cowboymod.knife.client.KgSwordThirdPerson}）会自动跟着这条手臂走，
 * <b>不需要</b>另算手臂矩阵。袖子是原版在 {@code PlayerModel.setupAnim} 里 copyFrom 的，
 * TAIL 覆盖后必须显式重设。
 *
 * <h2>旋转映射（与 {@code KgRevolverArmMixin} 逐字相同）</h2>
 * 作者骨架 = 原版骨架绕 Y 转 180°（线性部分 {@code C = Rz(π)}）。旋转矩阵按
 * {@code R_v = C·R_a·Cᵀ} 变换，用 ZYX 欧拉（{@code Rz·Ry·Rx}，与 Blockbench 一致）展开：
 * <pre>
 *   Rz(π)·Rz(rz)Ry(ry)Rx(rx)·Rz(π) = Rz(rz)·Ry(−ry)·Rx(−rx)
 * </pre>
 * 即 {@code xRot = −rx}、{@code yRot = −ry}、{@code zRot = +rz}。
 *
 * <p>K剑 与 kg 左轮的作者骨架右臂枢轴都是 {@code (5,22,0)}，所以这段映射原样复用。
 */
@Mixin(PlayerModel.class)
public abstract class KgSwordArmMixin {

    @Unique private static final float[] cowboy$kgSwordRot = new float[3];
    @Unique private static final double[] cowboy$kgSwordScratch = new double[3];

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$kgSwordArms(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                    float ageInTicks, float netHeadYaw, float headPitch,
                                    CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!KgSwordThirdPerson.enabled) return;
        if (!KgSword.isKgSword(player.getMainHandItem())) return;

        // 渲染插值 = ageInTicks − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 KgSwordThirdPerson 用。
        float partialTick = ageInTicks - player.tickCount;
        KgSwordAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(KgSwordAnim.model(player));
        if (model.isEmpty()) return;
        float t = KgSwordAnim.time(player, partialTick);

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        cowboy$kgSwordApply(self.rightArm, self.rightSleeve, model, "Right Arm", t);
        cowboy$kgSwordApply(self.leftArm, self.leftSleeve, model, "Left Arm", t);
    }

    @Unique
    private static void cowboy$kgSwordApply(ModelPart arm, ModelPart sleeve,
                              NpcModelData.Model model, String boneName, float t) {
        int id = YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0) return;
        cowboy$kgSwordRot[0] = 0F;
        cowboy$kgSwordRot[1] = 0F;
        cowboy$kgSwordRot[2] = 0F;
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), t, cowboy$kgSwordRot, cowboy$kgSwordScratch);
        NpcModelData.Bone bone = model.bones()[id];
        cowboy$kgSwordRot[0] += bone.staticRotX();
        cowboy$kgSwordRot[1] += bone.staticRotY();
        cowboy$kgSwordRot[2] += bone.staticRotZ();

        float x = -(float) Math.toRadians(cowboy$kgSwordRot[0]);
        float y = -(float) Math.toRadians(cowboy$kgSwordRot[1]);
        float z = (float) Math.toRadians(cowboy$kgSwordRot[2]);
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
