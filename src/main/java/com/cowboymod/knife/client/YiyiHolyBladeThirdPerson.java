package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiHolyBlade;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

/**
 * 「一一圣刃」的第三人称渲染（球棒 + 双臂联动，3.4.88）—— 与 K护手剑 / kg 左轮同一套解法。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃跟一一圣刃的动作也跟刚刚制作球棒一样第三人称可见」。
 * 一一圣刃是<b>双手</b>握棒（作者骨架自带 {@code Left_Arm}），所以
 * {@code YiyiHolyBladeArmMixin} 两条手臂都绑；本类只画 {@code Midas_sword} 子树
 * （含 {@code MIdas_sword_fx} 特效子骨）。
 *
 * <p>作者骨架的 {@code Right_Arm} 枢轴 = {@code (0.3125, 1.375, 0)} 格，与 K剑 完全一致，
 * 摆放数学同 {@link KgSwordThirdPerson}：{@code X = Rz180 · T(−pivot_arm)}。
 *
 * <p>一一圣刃<b>没有</b>动作开关（用户只要求一一刃加），所以这里恒定接管。
 */
public final class YiyiHolyBladeThirdPerson {

    /** 兜底开关：手臂映射万一在实机上不对，置 false 回到静态 {@code _in_hand} 模型。 */
    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private YiyiHolyBladeThirdPerson() {}

    /**
     * 画一次第三人称的球棒。
     *
     * @return {@code true} = 已接管，调用方应当取消原版渲染
     */
    public static boolean renderBlade(EntityModel<?> parentModel, AbstractClientPlayer player,
                                      ItemStack stack, PoseStack poseStack,
                                      MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        if (!YiyiHolyBlade.isYiyiHolyBlade(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        NpcModelData.Model model = NpcModelData.get(YiyiHolyBladeAnim.model(player));
        if (model.isEmpty()) return false;

        int blade = YiyiKnifeRenderer.boneId(model, "Midas_sword");
        int arm = YiyiKnifeRenderer.boneId(model, "Right_Arm");
        if (blade < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        float partialTick = YiyiHolyBladeAnim.partialTick(player);
        Clip clip = YiyiHolyBladeAnim.clip(player, partialTick);
        if (clip == null) return false;
        double seconds = worldSeconds(partialTick);

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
        X.identity()
                .rotateZ((float) Math.PI)
                .translate(-armBone.pivotX(), -armBone.pivotY(), -armBone.pivotZ());
        poseStack.mulPose(X);
        YiyiKnifeRenderer.renderSubtree(poseStack, bufferSource, model, blade, clip.time(),
                YiyiHolyBladeClient.INSTANCE.animatedTextures(), seconds,
                light, YiyiKnifeRenderer.overlay(), null, true);
        poseStack.popPose();
        return true;
    }

    /** 逐帧贴图（表情 A/B、特效）的时钟：与第一人称同一口径 = 世界秒。 */
    private static double worldSeconds(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? 0.0 : (mc.level.getGameTime() + partialTick) / 20.0;
    }
}
