package com.kghua.npcai.client.renderer;

import com.kghua.npcai.block.KcardDisplayCabinetBlock;
import com.kghua.npcai.block.KcardDisplayCabinetBlockEntity;
import com.kghua.npcai.data.KcardCabinetData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaternionf;

/**
 * K卡展示柜渲染器（M5.5 → 10-06 展示柜重置）：画烘焙柜体四边形 + 按 BE 状态动态绘制展示卡/铭牌。
 *
 * - 顶点数据来自 {@code assets/western_cowboy/kcard_cabinet.txt}（tools/bake_kcard_cabinet.py），
 *   坐标为「方块中心为原点、底面 y=0」，缩放后占地精确 1×1、高约 1.66 格；
 * - <b>朝向坑</b>：柜子模型正面 = +z（玻璃门侧）→ {@code rotateY(−toYRot)}；与网站方块的
 *   {@code 180 − toYRot}（模型正面 −z）差 180°，照抄会把柜子转反（实机第一步：面朝北放、
 *   玻璃门朝自己）；
 * - 批次顺序 = 数据文件组序（opaque → fullbright → glass）且 **动态卡片插在玻璃之前**：
 *   entityTranslucent 不写深度（1.21.1 实证），观感由绘制顺序决定 → 卡片先、玻璃后，
 *   玻璃才是「罩在前面」的效果；
 * - fullbright 组（两盏射灯）与动态卡片/铭牌（{@link KcardCabinetSlotDraw} 全 FULL_BRIGHT）
 *   夜里也能看清；
 * - 过期双保险：服务端 ticker 清槽广播之外，这里再按本地时钟判 {@code now >= expiresAt}
 *   直接不画（防掉包/卡同步）。
 */
public class KcardCabinetRenderer implements BlockEntityRenderer<KcardDisplayCabinetBlockEntity> {

    public KcardCabinetRenderer(BlockEntityRendererProvider.Context ctx) {}

    @Override
    public void render(KcardDisplayCabinetBlockEntity be, float tickDelta, PoseStack poseStack,
                       MultiBufferSource bufferSource, int light, int overlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) return;
        Direction facing = state.getValue(KcardDisplayCabinetBlock.FACING);

        KcardCabinetData.Model model = KcardCabinetData.get();
        if (model.isEmpty()) return;

        poseStack.pushPose();
        // 模型原点 = 方块中心底面上 → 平移到「方块中心 + 底面」
        poseStack.translate(0.5, 0.0, 0.5);
        // 朝向：模型正面 +z → θ = −toYRot（与网站方块差 180°，勿照抄）
        poseStack.mulPose(new Quaternionf().rotateY((float) Math.toRadians(-facing.toYRot())));
        PoseStack.Pose entry = poseStack.last();

        boolean slotsDrawn = false;
        for (KcardCabinetData.Group group : model.groups()) {
            if (group.translucent() && !slotsDrawn) {
                drawSlots(be, model, poseStack, bufferSource);   // 卡片先、玻璃后
                slotsDrawn = true;
            }
            RenderType type = group.translucent()
                ? RenderType.entityTranslucent(group.texture())   // 玻璃：最后批次（数据组序保证）
                : RenderType.entityCutoutNoCull(group.texture());
            VertexConsumer vc = bufferSource.getBuffer(type);
            int groupLight = group.fullbright() ? LightTexture.FULL_BRIGHT : light;
            for (KcardCabinetData.Poly p : group.quads()) {
                for (int i = 0; i < 4; i++) {
                    vc.addVertex(entry, p.pos[i * 3], p.pos[i * 3 + 1], p.pos[i * 3 + 2])
                        .setColor(group.r(), group.g(), group.b(), group.a())
                        .setUv(p.uv[i * 2], p.uv[i * 2 + 1])
                        .setOverlay(overlay)
                        .setLight(groupLight)
                        .setNormal(entry, p.nx, p.ny, p.nz);
                }
            }
        }
        if (!slotsDrawn) {
            drawSlots(be, model, poseStack, bufferSource);   // 兜底：数据异常无玻璃组时仍显示卡片
        }
        poseStack.popPose();
    }

    /** 六个展示位（按 BE 状态；空位/过期不画）+ 对应金色铭牌。 */
    private static void drawSlots(KcardDisplayCabinetBlockEntity be, KcardCabinetData.Model model,
                                  PoseStack poseStack, MultiBufferSource bufferSource) {
        KcardCabinetData.Anchor[] slots = model.slots();
        KcardCabinetData.Anchor[] plates = model.plates();
        if (slots.length == 0) return;   // 旧数据文件无锚点：静默降级为空柜
        long now = System.currentTimeMillis();
        int n = Math.min(slots.length, KcardDisplayCabinetBlockEntity.SLOTS);
        for (int i = 0; i < n; i++) {
            KcardDisplayCabinetBlockEntity.Slot s = be.slot(i);
            if (s == null || s.expiredAt(now)) continue;
            KcardCabinetSlotDraw.drawSlot(poseStack, bufferSource, slots[i], s.cardId(), s.finish(), s.back(), s.fx(), true);
            if (i < plates.length) {
                KcardCabinetSlotDraw.drawPlate(poseStack, bufferSource, plates[i], s.owner());
            }
        }
    }

    @Override
    public boolean shouldRenderOffScreen(KcardDisplayCabinetBlockEntity be) {
        return true;
    }

    @Override
    public int getViewDistance() {
        return 64;
    }
}
