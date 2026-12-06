package com.cowboymod.mixin.client;

import com.cowboymod.grenade.client.YuebingAnimClient;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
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
 * 第三人称：主手是玥饼手雷时，把作者烘焙骨架里 {@code Right Arm} 的旋转写进原版
 * {@link PlayerModel}（3.4.89）。
 *
 * <p>与 kg 左轮 / K护手剑 / 一一刃 同一条路：{@code setupAnim} TAIL 晚于原版的手臂姿态
 * （持物 {@code ArmPose}、挥击、拉弓…），早于渲染层读 {@code translateToHand} —— 所以手雷
 * （见 {@link com.cowboymod.grenade.client.YuebingThirdPerson}）自动跟着这条手臂走，
 * <b>不需要</b>另算手臂矩阵。袖子是原版在 {@code setupAnim} 里 copyFrom 的，
 * TAIL 覆盖后必须显式重设。
 *
 * <h2>旋转映射（与 {@code KgSwordArmMixin} 逐字相同）</h2>
 * 作者骨架 = 原版骨架绕 Y 转 180°（线性部分 {@code C = Rz(π)}）。旋转矩阵按
 * {@code R_v = C·R_a·Cᵀ} 变换，用 ZYX 欧拉（{@code Rz·Ry·Rx}，与 Blockbench 一致）展开：
 * <pre>
 *   Rz(π)·Rz(rz)Ry(ry)Rx(rx)·Rz(π) = Rz(rz)·Ry(−ry)·Rx(−rx)
 * </pre>
 * 即 {@code xRot = −rx}、{@code yRot = −ry}、{@code zRot = +rz}。
 *
 * <p>作者骨架的右臂枢轴是 {@code (5,22,0)} px，与 kg 左轮 / K剑 完全一致，映射原样复用。
 * 作者只为右臂做了动画（左臂无关键帧、也不参与持雷），所以左臂一个字都不碰。
 *
 * <p><b>只给本人看（3.4.94，用户口径）</b>：手臂动画只在渲染
 * {@code Minecraft.getInstance().player} 时接管；别的玩家在自己客户端看到的仍是
 * 原版持物手臂 + 上游静态 {@code _in_hand} 模型（{@link com.cowboymod.grenade.client.YuebingThirdPerson}
 * 同一口径）。
 */
@Mixin(PlayerModel.class)
public abstract class YuebingArmMixin {

    @Unique private static final float[] cowboy$yuebingRot = new float[3];
    @Unique private static final double[] cowboy$yuebingScratch = new double[3];

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$yuebingArm(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                   float ageInTicks, float netHeadYaw, float headPitch,
                                   CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (!com.cowboymod.grenade.client.YuebingThirdPerson.enabled) return;
        // 3.4.94：第三人称手臂动画只给本人（F5 自看）；别人视角保持原版手臂
        if (player != Minecraft.getInstance().player) return;
        // 第一人称（FPM 画本地身体）：手臂也让路，FP 表现与 3.4.88 完全一致
        if (com.cowboymod.knife.client.YiyiFirstPersonCompat.renderingLocalBody(player)) return;

        // 渲染插值 = ageInTicks − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 YuebingThirdPerson 用。
        float partialTick = ageInTicks - player.tickCount;
        YuebingAnimClient.setPartialTick(player.getId(), partialTick);

        YuebingAnimClient.ModelPose pose = YuebingAnimClient.poseOf(player, partialTick);
        if (pose == null) return;

        NpcModelData.Model model = NpcModelData.get(pose.model());
        if (model.isEmpty()) return;

        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        cowboy$yuebingApply(self.rightArm, self.rightSleeve, model, "Right Arm", pose.t());
    }

    @Unique
    private static void cowboy$yuebingApply(ModelPart arm, ModelPart sleeve,
                              NpcModelData.Model model, String boneName, float t) {
        int id = com.cowboymod.knife.client.YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0 || arm == null) return;
        cowboy$yuebingRot[0] = 0F;
        cowboy$yuebingRot[1] = 0F;
        cowboy$yuebingRot[2] = 0F;
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), t, cowboy$yuebingRot, cowboy$yuebingScratch);
        NpcModelData.Bone bone = model.bones()[id];
        cowboy$yuebingRot[0] += bone.staticRotX();
        cowboy$yuebingRot[1] += bone.staticRotY();
        cowboy$yuebingRot[2] += bone.staticRotZ();

        float x = -(float) Math.toRadians(cowboy$yuebingRot[0]);
        float y = -(float) Math.toRadians(cowboy$yuebingRot[1]);
        float z = (float) Math.toRadians(cowboy$yuebingRot[2]);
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
