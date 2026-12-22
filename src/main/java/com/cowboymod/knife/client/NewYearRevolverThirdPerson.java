package com.cowboymod.knife.client;

import com.cowboymod.knife.NewYearRevolver;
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
 * 元旦限定左轮三套的第三人称渲染（3.5.3）—— 与 {@link KgRevolverThirdPerson} 同一套
 * {@code ArmedModel.translateToHand} + 烘焙骨架 {@code 枪} 子树方案。
 */
public final class NewYearRevolverThirdPerson {

    public static boolean enabled = true;

    private static final Matrix4f X = new Matrix4f();

    private NewYearRevolverThirdPerson() {}

    public static boolean renderGun(EntityModel<?> parentModel, AbstractClientPlayer player,
                                    ItemStack stack, PoseStack poseStack,
                                    MultiBufferSource bufferSource, int light) {
        if (!enabled || player == null || parentModel == null) return false;
        if (!NewYearRevolver.isNewYear(stack)) return false;
        if (player.getMainHandItem() != stack) return false;
        if (player.getMainArm() != HumanoidArm.RIGHT) return false;
        if (!(parentModel instanceof ArmedModel armed)) return false;

        NpcModelData.Model model = NpcModelData.get(NewYearRevolverAnim.model(player));
        if (model.isEmpty()) return false;

        int gun = YiyiKnifeRenderer.boneId(model, "枪");
        int arm = YiyiKnifeRenderer.boneId(model, "Right Arm");
        if (gun < 0 || arm < 0) return false;
        NpcModelData.Bone armBone = model.bones()[arm];

        float t = NewYearRevolverAnim.time(player, NewYearRevolverAnim.partialTick(player));
        MuzzleFx fx = NewYearRevolverAnim.phase(player) == NewYearRevolverAnim.Phase.FIRE
                ? KgRevolverClient.MUZZLE : null;

        poseStack.pushPose();
        armed.translateToHand(player.getMainArm(), poseStack);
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
