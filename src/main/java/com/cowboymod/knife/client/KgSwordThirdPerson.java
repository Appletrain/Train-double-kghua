package com.cowboymod.knife.client;

import com.cowboymod.knife.KgSword;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

/**
 * K护手剑的第三人称渲染（剑 + 手臂联动，3.4.86）—— 与 kg 左轮完全同一套解法。
 *
 * <p>用户口径（2026-11-11）：「同时第三人称也制作，跟上一把左轮一样外部显示」。
 *
 * <h2>摆放数学（与 {@link KgRevolverThirdPerson} 逐字相同）</h2>
 * 作者骨架 = 原版玩家骨架绕 Y 转 180°：{@code Cmap(q) = Rz180·q + (0,1.5,0)}（q 单位 = 格）。
 * 原版 {@code translateToHand(arm)} 给出的局部系是「枢轴为原点、已随手旋转、数字单位为格」，
 * 它到世界（模型空间）的映射是 {@code v ↦ pivot_v + R_v·v}。
 *
 * <p>要让作者空间里的剑点 {@code p} 落到 {@code Cmap(M_sword(p))}，只需在这个系里再压一个
 * <pre>
 *   X = Rz180 · T(−pivot_arm)
 * </pre>
 * 然后照常遍历 {@code 剑} 骨（它自己的局部矩阵 {@code L_剑} 会把剩下的活干完）。
 *
 * <p>K剑 的 {@code Right Arm} 枢轴 = {@code (5,22,0)}，与 kg 左轮的作者骨架一致，
 * 所以 {@code KgRevolverArmMixin} 的旋转映射 {@code xRot=−rx、yRot=−ry、zRot=+rz}
 * 可以直接复用 —— 本类的兄弟 mixin {@code KgSwordArmMixin} 就是照那份写的。
 *
 * <p>只画 {@code 剑} 子树（含护手/剑身/光），两条手臂由原版 {@code PlayerModel} 负责；
 * 不依赖物品模型的 {@code display}（第三人称原版渲染已被取消）。
 */
public final class KgSwordThirdPerson {

    /**
     * 兜底开关：手臂映射万一在实机上不对，把它置 false 就回到「静态 {@code _in_hand} 模型 +
     * 原版球棒姿势」。
     */
    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private KgSwordThirdPerson() {}

    /**
     * 画一次第三人称的剑。
     *
     * @param parentModel {@code ItemInHandLayer.getParentModel()}（{@code PlayerModel}，实现了
     *                    {@link ArmedModel}）
     * @return {@code true} = 已接管，调用方应当取消原版渲染
     */
    public static boolean renderSword(EntityModel<?> parentModel, AbstractClientPlayer player,
                                      ItemStack stack, PoseStack poseStack,
                                      MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        if (!KgSword.isKgSword(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        // 作者把剑挂在右臂下；左手玩家（mainArm=LEFT）走兜底（静态 _in_hand 模型）
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        NpcModelData.Model model = NpcModelData.get(KgSwordAnim.model(player));
        if (model.isEmpty()) return false;

        int sword = YiyiKnifeRenderer.boneId(model, "剑");
        int arm = YiyiKnifeRenderer.boneId(model, "Right Arm");
        if (sword < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        float t = KgSwordAnim.time(player, KgSwordAnim.partialTick(player));

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
        // Rz180·T(−pivot_arm)（单位：格）
        X.identity()
                .rotateZ((float) Math.PI)
                .translate(-armBone.pivotX(), -armBone.pivotY(), -armBone.pivotZ());
        poseStack.mulPose(X);
        YiyiKnifeRenderer.renderSubtree(poseStack, bufferSource, model, sword, t, null, 0.0,
                light, YiyiKnifeRenderer.overlay(), null, true);
        poseStack.popPose();
        return true;
    }
}
