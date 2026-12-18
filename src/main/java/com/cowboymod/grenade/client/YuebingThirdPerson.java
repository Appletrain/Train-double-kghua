package com.cowboymod.grenade.client;

import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import com.cowboymod.knife.client.YiyiKnifeRenderer;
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
 * 玥饼手雷的第三人称渲染（3.4.89）—— 与 kg 左轮 / K护手剑 / 一一刃 完全同一套解法。
 *
 * <p>用户口径（2026-11-11）：「使用现在这种制作技术来重新制作，拿出时固定为手持动作，
 * 开始蓄力时候播放蓄力开始动画，蓄力中持续播放蓄力持续动画，扔出时立马播放扔出动画」。
 *
 * <h2>分工</h2>
 * <ul>
 *   <li><b>手臂</b>：{@code CowboyPoses} 在 {@code PlayerModel.setupAnim} 末尾把作者
 *       {@code 手持/蓄力开始/蓄力持续/扔出} 里 {@code Right Arm} 的旋转写进原版右臂；</li>
 *   <li><b>手雷</b>：本类只画 {@code 月饼} 子树，靠 {@code translateToHand} 挂到那条手臂上
 *       —— 手臂和手雷联动，同一段 clip、同一时刻。</li>
 * </ul>
 *
 * <h2>摆放数学（与 kg 左轮 / K剑 逐字相同）</h2>
 * 作者骨架 = 原版玩家骨架绕 Y 转 180°：{@code Cmap(q) = Rz180·q + (0,1.5,0)}（q 单位 = 格）。
 * 原版 {@code translateToHand(arm)} 给出的局部系是「枢轴为原点、已随手旋转、数字单位为格」，
 * 它到世界（模型空间）的映射是 {@code v ↦ pivot_v + R_v·v}。
 * 要让作者空间里的手雷点 {@code p} 落到 {@code Cmap(M_雷(p))}，只需在这个系里再压一个
 * <pre>
 *   X = Rz180 · T(−pivot_arm)
 * </pre>
 *
 * <p><b>为什么还要处理「空手」</b>：上游 {@code GrenadeItem.onStoppedUsing} 造完投掷物就
 * {@code ItemStack.shrink(...)}，扔出瞬间手上已经没东西了，原版
 * {@code ItemInHandLayer.renderArmWithItem} 根本不会被调用。而「扔出」动画有 0.5s，
 * 所以 {@link io.wifi.starrailexpress.contract.client.PlayerPoseRenderRegistry#AFTER_HELD_ITEMS} 在 {@code render} 末尾
 * 补一次空手分支，保证这 0.5s 里手雷还在手上飞出去。
 *
 * <p><b>只给本人看（3.4.94，用户口径）</b>：「玥饼的第三人称…别人视角的情况下不使用动画，
 * 只有自己才能看见动画。」所以本类所有接管（持雷 / 空手扔出）都只在
 * {@code player == Minecraft.getInstance().player} 时生效；手臂同理见
 * {@code CowboyPoses}。别的玩家在自己客户端看到的是<b>上游静态 {@code _in_hand} 物品
 * 模型 + 原版持物手臂</b>（与一一刃「动作关」时的口径一致）。
 * 飞行 / 爆炸是投掷物与世界事件，不在此列，仍照常播放。
 */
public final class YuebingThirdPerson {

    /**
     * 兜底开关：手臂映射万一在实机上不对，把它置 false 就回到「静态 {@code _in_hand} 模型 +
     * 原版持物姿势」。
     */
    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private YuebingThirdPerson() {}

    /**
     * 画一次第三人称的手雷（主手拿着时由 {@code renderArmWithItem} 调用）。
     *
     * @return {@code true} = 已接管，调用方应当取消原版渲染
     */
    public static boolean renderHeld(EntityModel<?> parentModel, AbstractClientPlayer player,
                                     ItemStack stack, PoseStack poseStack,
                                     MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        // 3.4.94：第三人称动作只给本人看；别人视角保持上游静态模型 + 原版手臂
        if (player != Minecraft.getInstance().player) return false;
        if (!YuebingGrenade.isYuebing(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        return draw(parentModel, player, poseStack, bufferSource, light);
    }

    /**
     * 空手补画（扔出段专用，见类注释）。
     *
     * @return {@code true} = 画了
     */
    public static boolean renderEmptyHand(EntityModel<?> parentModel, AbstractClientPlayer player,
                                          PoseStack poseStack, MultiBufferSource bufferSource,
                                          int light) {
        if (!enabled || player == null || parentModel == null) return false;
        // 3.4.94：同 renderHeld，扔出段也只给本人看
        if (player != Minecraft.getInstance().player) return false;
        if (!player.getMainHandItem().isEmpty()) return false;
        return draw(parentModel, player, poseStack, bufferSource, light);
    }

    private static boolean draw(EntityModel<?> parentModel, AbstractClientPlayer player,
                                PoseStack poseStack, MultiBufferSource bufferSource, int light) {
        // 第一人称（FPM 画本地身体）：让路给物品模型，FP 表现与 3.4.88 完全一致
        if (YiyiFirstPersonCompat.renderingLocalBody(player)) return false;
        // 作者把手雷挂在右臂下；左手玩家（mainArm=LEFT）走兜底（静态 _in_hand 模型）
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        float partialTick = YuebingAnimClient.partialTick(player.getId());
        YuebingAnimClient.ModelPose pose = YuebingAnimClient.poseOf(player, partialTick);
        if (pose == null) return false;

        NpcModelData.Model model = NpcModelData.get(pose.model());
        if (model.isEmpty()) return false;
        int cake = YiyiKnifeRenderer.boneId(model, "月饼");
        int arm = YiyiKnifeRenderer.boneId(model, "Right Arm");
        if (cake < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
        // Rz180·T(−pivot_arm)（单位：格）
        X.identity()
                .rotateZ((float) Math.PI)
                .translate(-armBone.pivotX(), -armBone.pivotY(), -armBone.pivotZ());
        poseStack.mulPose(X);
        YiyiKnifeRenderer.renderSubtree(poseStack, bufferSource, model, cake, pose.t(), null, 0.0,
                light, YiyiKnifeRenderer.overlay(), null, true);
        poseStack.popPose();
        return true;
    }
}
