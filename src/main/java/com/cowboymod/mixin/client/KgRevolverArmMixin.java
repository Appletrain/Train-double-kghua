package com.cowboymod.mixin.client;

import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.client.KgRevolverAnim;
import com.cowboymod.knife.client.KgRevolverThirdPerson;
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
 * 第三人称：主手是 kg 左轮时，把作者烘焙骨架里两条手臂的旋转写进原版 {@link PlayerModel}（3.4.80）。
 *
 * <p><b>为什么在 {@code setupAnim} TAIL</b>：晚于原版的手臂姿态（持物 {@code ArmPose}、
 * 挥击、拉弓…），早于渲染层读 {@code translateToHand}——所以枪（见
 * {@link com.cowboymod.knife.client.KgRevolverThirdPerson}）会自动跟着这条手臂走，
 * <b>不需要</b>另算手臂矩阵。袖子是原版在 {@code PlayerModel.setupAnim} 里 copyFrom 的，
 * TAIL 覆盖后必须显式重设。
 *
 * <h2>旋转映射</h2>
 * 作者骨架 = 原版骨架绕 Y 转 180°（线性部分 {@code C = Rz(π)}）。旋转矩阵按
 * {@code R_v = C·R_a·Cᵀ} 变换，用 ZYX 欧拉（{@code Rz·Ry·Rx}，与 Blockbench 一致）展开：
 * <pre>
 *   Rz(π)·Rz(rz)Ry(ry)Rx(rx)·Rz(π) = Rz(rz)·Ry(−ry)·Rx(−rx)
 * </pre>
 * 即 {@code xRot = −rx}、{@code yRot = −ry}、{@code zRot = +rz}。
 * （离线数值核对：5 组角度最大误差 2.2e-16；写成 {@code (−rx,+ry,−rz)} 会差到 1.9。）
 *
 * <p>注意与 {@code WardenArmAnimMixin} 那条 {@code xRot = −radians(bbX)} 的关系：那一段的
 * y/z 关键帧全为 0，所以两者在监守者上完全一致，不冲突。
 */
@Mixin(PlayerModel.class)
public abstract class KgRevolverArmMixin {

    @Unique private static final float[] cowboy$kgRevolverRot = new float[3];
    @Unique private static final double[] cowboy$kgRevolverScratch = new double[3];

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$kgRevolverArms(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                       float ageInTicks, float netHeadYaw, float headPitch,
                                       CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!KgRevolverThirdPerson.enabled) return;
        if (!KgRevolver.isKgRevolver(player.getMainHandItem())) return;

        // 渲染插值 = ageInTicks − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 KgRevolverThirdPerson 用。
        float partialTick = ageInTicks - player.tickCount;
        KgRevolverAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(KgRevolverAnim.model(player));
        if (model.isEmpty()) return;
        float t = KgRevolverAnim.time(player, partialTick);

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        cowboy$kgRevolverApply(self.rightArm, self.rightSleeve, model, "Right Arm", t);
        cowboy$kgRevolverApply(self.leftArm, self.leftSleeve, model, "Left Arm", t);
    }

    @Unique
    private static void cowboy$kgRevolverApply(ModelPart arm, ModelPart sleeve,
                              NpcModelData.Model model, String boneName, float t) {
        int id = YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0) return;
        cowboy$kgRevolverRot[0] = 0F;
        cowboy$kgRevolverRot[1] = 0F;
        cowboy$kgRevolverRot[2] = 0F;
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), t, cowboy$kgRevolverRot, cowboy$kgRevolverScratch);
        NpcModelData.Bone bone = model.bones()[id];
        cowboy$kgRevolverRot[0] += bone.staticRotX();
        cowboy$kgRevolverRot[1] += bone.staticRotY();
        cowboy$kgRevolverRot[2] += bone.staticRotZ();

        float x = -(float) Math.toRadians(cowboy$kgRevolverRot[0]);
        float y = -(float) Math.toRadians(cowboy$kgRevolverRot[1]);
        float z = (float) Math.toRadians(cowboy$kgRevolverRot[2]);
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
