package com.cowboymod.warden.client;

import com.kghua.npcai.client.renderer.NpcModelRenderer;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 监守者共鸣出场渲染（3.4.17）。
 *
 * <p>用户口径（2026-10-20）：直接使用 {@code 模型动画/监守者娘2.0.bbmodel} 里的
 * {@code extra2} 动画，整段原速播放（161/24 s ≈ 6.708s），不再借用原版监守者模型。
 * 模型由 {@code tools/bake_warden_girl.py} 烘焙成 {@code npc_emerge_girl.txt}
 * （151 骨 / 538 立方体 / 3220 面 / 单张 512² 贴图 / 10 根静态旋转骨骼）。
 *
 * <p>朝向固定为服务端下发并锁定的 bodyYaw（{@link WardenAnimClient#emergeYaw}），
 * 不读 {@code player.yBodyRot}——玩家左右晃动/转头都不会改变模型面向。
 *
 * <p>绘制点（3.4.21）：{@code LivingEntityRenderer.render} 的 HEAD——此时 PoseStack 已由
 * {@code EntityRenderDispatcher} 平移到玩家插值脚底，且原版 renderer 还没跑任何内容；
 * {@code WardenPlayerRenderMixin} 画完模型后直接取消原版 renderer，因此原版身体/图层/
 * 名字牌/手持物一律不会出现在原地。只需把「落点 − 玩家当前位置」的差值平移上去
 * （抵消传送包迟到），再把模型原点上交给 {@link NpcModelRenderer#renderModel}。
 * 灯光固定 FULL_BRIGHT：过场可能发生在熄灯车厢，且这道演出不应被环境亮度吃掉。
 */
public final class WardenAnimRenderer {
    private WardenAnimRenderer() {}

    /** 烘焙模型（模型原点=脚底、正面 −z、y 向上）。 */
    public static final ResourceLocation MODEL =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "npc_emerge_girl.txt");

    /** 客户端启动时后台预载（约 3.2MB txt / 5.8 万轨道键），避免第一次共鸣卡一帧。 */
    public static void preload() {
        NpcModelData.get(MODEL);
    }

    public static void render(AbstractClientPlayer player, float partialTick, PoseStack poseStack,
                              MultiBufferSource bufferSource, int packedLight) {
        if (player == null) return;
        float t = WardenAnimClient.emergeTime(player, partialTick);
        if (t < 0F) return;
        float yaw = WardenAnimClient.emergeYaw(player.getUUID());
        if (Float.isNaN(yaw)) return;
        NpcModelData.Model model = NpcModelData.get(MODEL);
        if (model.isEmpty()) return;

        poseStack.pushPose();
        // 动画开始包可能先于实体传送包到达：开始一两帧实体还在旧位置，
        // 用服务端下发的落点把模型平移回去，避免远处客户端看到模型在旧位置闪一下。
        Vec3 anchor = WardenAnimClient.emergeAnchor(player.getUUID());
        if (anchor != null) {
            poseStack.translate(
                    anchor.x - Mth.lerp(partialTick, player.xo, player.getX()),
                    anchor.y - Mth.lerp(partialTick, player.yo, player.getY()),
                    anchor.z - Mth.lerp(partialTick, player.zo, player.getZ()));
        }
        NpcModelRenderer.renderModel(poseStack, bufferSource, model, t, yaw,
                LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        poseStack.popPose();
    }
}
