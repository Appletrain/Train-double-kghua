package com.cowboymod.warden.client;

import com.kghua.npcai.client.renderer.NpcModelRenderer;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;

/**
 * 手臂特殊形态的悬浮双拳渲染（3.4.29 起右手，3.4.33 起左右两臂）。
 *
 * <p>绘制点与出场模型相同：{@code LivingEntityRenderer.render} HEAD——此时 PoseStack
 * 已由 {@code EntityRenderDispatcher} 平移到玩家插值脚底，模型坐标（y 向上、正面 −z、
 * 原点=脚底）可以直接画，不需要额外的身体姿态变换。
 *
 * <p>朝向用<b>身体</b> yaw（{@code yBodyRot}），与镜头/挥击动画一致；玩家转头不影响
 * 悬浮臂朝向。模型本身是照着 3 格高的参考人物微调的，用户口径（2026-10-21）：
 * 人物模型只作距离参考、不使用，手臂就按烘焙坐标悬浮在玩家右侧，<b>不做缩放/偏移</b>。
 *
 * <p>跳过的情况：出场动画期间（整段原版 renderer 已被取消，且出场模型自带手臂）、
 * 被监守者视野完全隐藏的玩家（身体都不画，手也不该露出来）、旁观者。
 */
public final class WardenFistRenderer {
    private WardenFistRenderer() {}

    public static void render(AbstractClientPlayer player, float partialTick, PoseStack poseStack,
                              MultiBufferSource bufferSource, int packedLight) {
        if (player == null || !player.isAlive() || player.isSpectator()) return;
        if (WardenAnimClient.isEmerging(player)) return;
        if (WardenClient.isHiddenPlayer(player)) return;
        // 隐身药水等原版隐身同样不该露出悬浮拳（隐藏/出场判定已在上面单独拦掉）
        if (player.isInvisible()) return;
        if (!WardenFistClient.isSpecial(player)) return;

        WardenFistClient.Clip clip = WardenFistClient.clip(player.getUUID(), partialTick);
        if (clip == null) return;
        NpcModelData.Model model = NpcModelData.get(clip.model());
        if (model.isEmpty()) return;

        float yaw = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
        poseStack.pushPose();
        NpcModelRenderer.renderModel(poseStack, bufferSource, model, clip.time(), yaw,
                packedLight, OverlayTexture.NO_OVERLAY);
        poseStack.popPose();
    }
}
