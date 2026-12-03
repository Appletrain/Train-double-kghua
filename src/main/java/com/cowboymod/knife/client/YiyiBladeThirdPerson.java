package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiBlade;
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
 * 「一一刃」的第三人称渲染（刀 + 右臂联动，3.4.88）—— 与 K护手剑 / kg 左轮同一套解法。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃跟一一圣刃的动作也跟刚刚制作球棒一样第三人称可见，
 * 只不过一一刃的左手没有进行修改，所以左手还是正常手不绑定。」
 *
 * <h2>摆放数学（与 {@link KgSwordThirdPerson} 逐字相同）</h2>
 * 作者骨架的 {@code Right_Arm} 枢轴 = {@code (0.3125, 1.375, 0)} 格，与 K剑 / kg 左轮完全一致，
 * 所以原版 {@code translateToHand(RIGHT)} 给出的局部系里再压一个
 * <pre>X = Rz180 · T(−pivot_arm)</pre>
 * 即可；之后照常遍历 {@code 一一刃} 骨（它自己的局部矩阵会把剩下的活干完）。
 *
 * <p>只画刀身子树；两条手臂由原版 {@code PlayerModel} 负责（一一刃只绑右手）。
 *
 * <p>用户 2026-11-11：一一刃单独一个「动作开 / 动作关」开关（{@link YiyiBladeActionClient}）。
 * 关闭时本类与 {@code YiyiBladeArmMixin} 都不接管，别人看到的就是上游静态 {@code _in_hand}
 * 模型 + 原版持刀姿势。
 */
public final class YiyiBladeThirdPerson {

    /** 兜底开关：手臂映射万一在实机上不对，置 false 回到静态 {@code _in_hand} 模型。 */
    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private YiyiBladeThirdPerson() {}

    /**
     * 画一次第三人称的刀。
     *
     * @return {@code true} = 已接管，调用方应当取消原版渲染
     */
    public static boolean renderBlade(EntityModel<?> parentModel, AbstractClientPlayer player,
                                      ItemStack stack, PoseStack poseStack,
                                      MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        if (!YiyiBlade.isYiyiBlade(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        // 作者把刀挂在右臂下；左手玩家（mainArm=LEFT）走兜底（静态 _in_hand 模型）
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        // ★ 用户 2026-11-11：一一刃独有的「动作开/关」——关闭时别人看到的是上游动作
        if (!YiyiBladeActionClient.enabled(player)) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        NpcModelData.Model model = NpcModelData.get(YiyiBladeAnim.model(player));
        if (model.isEmpty()) return false;

        int blade = YiyiKnifeRenderer.boneId(model, "一一刃");
        int arm = YiyiKnifeRenderer.boneId(model, "Right_Arm");
        if (blade < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        float partialTick = YiyiBladeAnim.partialTick(player);
        Clip clip = YiyiBladeAnim.clip(player, partialTick);
        if (clip == null) return false;
        double seconds = worldSeconds(partialTick);

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
        // Rz180·T(−pivot_arm)（单位：格）
        X.identity()
                .rotateZ((float) Math.PI)
                .translate(-armBone.pivotX(), -armBone.pivotY(), -armBone.pivotZ());
        poseStack.mulPose(X);
        YiyiKnifeRenderer.renderSubtree(poseStack, bufferSource, model, blade, clip.time(),
                YiyiBladeClient.INSTANCE.animatedTextures(), seconds,
                light, YiyiKnifeRenderer.overlay(), null, true);
        poseStack.popPose();
        return true;
    }

    /** 逐帧贴图（刀身 10 帧）的时钟：与第一人称同一口径 = 世界秒。 */
    private static double worldSeconds(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? 0.0 : (mc.level.getGameTime() + partialTick) / 20.0;
    }
}
