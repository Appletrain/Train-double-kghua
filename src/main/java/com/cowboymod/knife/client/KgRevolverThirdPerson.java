package com.cowboymod.knife.client;

import com.cowboymod.knife.KgRevolver;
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
 * kg 左轮的第三人称渲染（枪 + 手臂联动，3.4.80）。
 *
 * <p>用户的问题「他们的红色枪皮在第三人称也可以看到动作，怎么做到的」的答案见计划文档：
 * 上游是用 Player Animator 库摆手臂 + {@code BakedModel} 每帧现算四边形。我们不复刻那套，
 * 改用本 mod 已有的两个零件：<b>烘焙骨架</b>（{@link NpcModelData}）+ 原版的
 * {@code ArmedModel.translateToHand}。
 *
 * <h2>摆放数学（已在生成器里逐点验证）</h2>
 * 作者骨架 = 原版玩家骨架绕 Y 转 180°：{@code Cmap(q) = Rz180·q + (0,1.5,0)}（q 单位 = 格）。
 * 原版 {@code translateToHand(arm)} 给出的局部系是「枢轴为原点、已随手旋转、数字单位为格」，
 * 它到世界（模型空间）的映射是 {@code v ↦ pivot_v + R_v·v}。
 *
 * <p>要让作者空间里的枪点 {@code p} 落到 {@code Cmap(M_gun(p))}，只需在这个系里再压一个
 * <pre>
 *   X = Rz180 · T(−pivot_arm)
 * </pre>
 * 然后<b>照常</b>遍历 {@code 枪} 骨（它自己的局部矩阵 {@code L_枪} 会把剩下的活干完）：
 * <pre>
 *   M_gun = M_arm·L_枪,  M_arm(q) = R_a(q − pivot) + pivot
 *   ⇒ pivot_v + R_v·X·(L_枪·p) = Cmap(M_gun(p))   ✔
 * </pre>
 * 所以<b>不需要</b>自己算手臂矩阵——{@code translateToHand} 用的就是
 * {@code KgRevolverArmMixin} 刚写进 {@code rightArm} 的角度，手臂和枪天然联动。
 *
 * <p>不依赖 {@code GeneralModel.getTransforms()} / 物品模型的 {@code display}：
 * 上游 {@code GeneralModel} 把它整块代理给了默认模型，皮肤 JSON 里的 display 在运行时
 * 是<b>死的</b>（详见计划文档「已核实的事实」）。
 */
public final class KgRevolverThirdPerson {

    /**
     * 兜底开关：手臂映射万一在实机上不对，把它置 false 就回到「静态 {@code _in_hand} 模型 +
     * 上游持枪姿势」（用户允许的退路）。
     */
    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private KgRevolverThirdPerson() {}

    /**
     * 画一次第三人称的枪。
     *
     * @param parentModel {@code ItemInHandLayer.getParentModel()}（{@code PlayerModel}，实现了
     *                    {@link ArmedModel}）
     * @return {@code true} = 已接管，调用方应当取消原版渲染
     */
    public static boolean renderGun(EntityModel<?> parentModel, AbstractClientPlayer player,
                                    ItemStack stack, PoseStack poseStack,
                                    MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        if (!KgRevolver.isKgRevolver(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        // 作者把枪挂在右臂下；左手玩家（mainArm=LEFT）走兜底（静态 _in_hand 模型）
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        NpcModelData.Model model = NpcModelData.get(KgRevolverAnim.model(player));
        if (model.isEmpty()) return false;

        int gun = YiyiKnifeRenderer.boneId(model, "枪");
        int arm = YiyiKnifeRenderer.boneId(model, "Right Arm");
        if (gun < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        float t = KgRevolverAnim.time(player, KgRevolverAnim.partialTick(player));
        MuzzleFx fx = KgRevolverAnim.phase(player) == KgRevolverAnim.Phase.FIRE
                ? KgRevolverClient.MUZZLE : null;

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
        // Rz180·T(−pivot_arm)（单位：格）
        X.identity()
                .rotateZ((float) Math.PI)
                .translate(-armBone.pivotX(), -armBone.pivotY(), -armBone.pivotZ());
        poseStack.mulPose(X);
        YiyiKnifeRenderer.renderSubtree(poseStack, bufferSource, model, gun, t, null, 0.0,
                light, YiyiKnifeRenderer.overlay(), fx, true);
        poseStack.popPose();
        return true;
    }
}
