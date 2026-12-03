package com.kghua.npcai.client.renderer;

import com.kghua.npcai.data.WebsiteSceneData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;

/**
 * 网站方块场景渲染（09-14 改版）：把烘焙好的「人物 + 画架 + 椅子 + 标牌」整个场景画成方块模型。
 *
 * - 顶点数据来自 {@link WebsiteSceneData}（离线烘焙的四边形，模型局部坐标 = 方块中心为原点、底面 y=0），
 *   1:1 真实比例，模型会超出 1×1 格子（方块命中盒仍是默认 1×1×1，伸出格子的部分由客户端
 *   {@code WebsiteBlockClickHandler} 补命中 → 点模型任意处都能跳转）。
 * - 朝向：换算成与 blockstate 的 y 旋转完全等价的 {@code rotateY(180° - facing.toYRot())} —— 静态模型的
 *   正面是它的 -z 面（原版熔炉 #front 在 north 面、blockstate facing=north → y:0 可证；网站方块旧头颅模型
 *   把皮肤脸的 UV 放在 north 面同理），所以「模型 -z 面朝 FACING 方向」= 站在放置者那一侧的人看到模型正面。
 *   （注意：方块 BE 用 font 画的文字平面正面是 +z，故小脑榜文字用的是差 180° 的 rotateY(toYRot)，两者并存不冲突。）
 * - 渲染类型：{@code entityCutoutNoCull}（模型材质是 MASK 裁切、doubleSided，且四边形需要 QUADS 顶点模式）。
 * - 标牌组（画布贴图）用 FULL_BRIGHT 常亮，夜里也能看清「点击前往列车小网站」；其余走方块位置世界光照。
 */
public final class WebsiteSceneRenderer {

    private WebsiteSceneRenderer() {}

    /**
     * 在已定位到方块原点的 pose 上绘制整个场景。
     *
     * @param pose    方块渲染的 PoseStack（BE 渲染器给的已是方块原点）
     * @param buffers 顶点缓冲
     * @param facing  方块朝向（模型正面所朝方向）
     * @param light   方块位置的打包光照（常亮组不使用）
     * @param overlay 覆盖层（一般为 OverlayTexture.NO_OVERLAY）
     */
    public static void render(PoseStack pose, MultiBufferSource buffers, Direction facing, int light, int overlay) {
        WebsiteSceneData.Model model = WebsiteSceneData.get();
        if (model.isEmpty()) return;

        pose.pushPose();
        // 模型原点 = 方块中心底面上 → 平移到「方块中心 + 底面」
        pose.translate(0.5, 0.0, 0.5);
        // 朝向：等价于 blockstate 的 y 旋转（模型 -z → FACING，即正面朝放置者）
        pose.mulPose(new Quaternionf().rotateY((float) Math.toRadians(180.0 - facing.toYRot())));
        PoseStack.Pose entry = pose.last();

        for (WebsiteSceneData.Group group : model.groups()) {
            VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(group.texture()));
            int groupLight = group.fullbright() ? LightTexture.FULL_BRIGHT : light;
            for (WebsiteSceneData.Poly p : group.quads()) {
                for (int i = 0; i < 4; i++) {
                    vc.addVertex(entry, p.pos[i * 3], p.pos[i * 3 + 1], p.pos[i * 3 + 2])
                        .setColor(255, 255, 255, 255)
                        .setUv(p.uv[i * 2], p.uv[i * 2 + 1])
                        .setOverlay(overlay)
                        .setLight(groupLight)
                        .setNormal(entry, p.nx, p.ny, p.nz);
                }
            }
        }
        pose.popPose();
    }
}
