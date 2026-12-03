package com.cowboymod.knife.client;

import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaternionf;

/**
 * 枪口烟雾 + 火光（3.4.80）。
 *
 * <p>两套贴图都是<b>纵向长条</b>（烟雾 8 帧 128×1024、火光 4 帧 128×512），
 * 用 {@link FrameTex#vOffset(double)} 逐帧换 v —— 和一一圣刃的表情卡/刀身长条完全同一套
 * 「GIF 式」做法（用户第一版看不到效果，就是因为上一版只给了贴图和说明、没有画）。
 *
 * <p><b>钉在骨骼上</b>：{@link #bone()} 是模型里一个<b>没有面</b>的定位骨（kg 左轮里叫
 * {@code muzzle}）。渲染器遍历到这个骨时记下它枢轴在相机空间的坐标，整具模型画完后在那里叠两层
 * 四边形 —— 枪怎么动、手臂怎么转，特效都跟着枪口走。
 *
 * <p>尺寸：{@link #quadUnits()} 是<b>模型单位</b>（× {@link NpcModelData#POS_UNIT} = 格）。
 * 用户实测「四边形边长 1.75 模型单位 / 0.1094 格」是按 1/4 动画模型的枪口口径 0.44 定的，
 * 烟团从 1 倍口径长到 3.3 倍。
 */
public record MuzzleFx(String bone,
                       ResourceLocation smokeTexture, FrameTex smoke,
                       ResourceLocation flashTexture, FrameTex flash,
                       float quadUnits) {

    /** 一整轮到多久（烟比火光长得多，按长的算）。 */
    public float life() {
        return Math.max(smoke.period(), flash.period());
    }

    /**
     * 画两层。调用前 pose stack 必须已经<b>平移到枪口</b>（原点 = 枪口、还没有旋转）。
     *
     * @param age       开枪后过了多少秒
     * @param light     场景光（烟雾用；火光恒为 {@link LightTexture#FULL_BRIGHT}）
     * @param billboard {@code true} = 第三人称（要转到镜头朝向）；
     *                  {@code false} = 第一人称（本来就在相机空间，XY 平面天然正对镜头）
     */
    public void draw(PoseStack poseStack, MultiBufferSource bufferSource,
                     float age, int light, boolean billboard) {
        if (age < 0.0F || age >= life()) {
            return;
        }
        if (billboard) {
            // 把「当前朝向」反掉、再乘相机朝向 → 四边形正对镜头。
            // setFromUnnormalized 会自己处理 1/16 这类等比缩放。
            Quaternionf q = new Quaternionf()
                    .setFromUnnormalized(poseStack.last().pose())
                    .invert()
                    .mul(Minecraft.getInstance().gameRenderer.getMainCamera().rotation());
            poseStack.mulPose(q);
        }
        float half = quadUnits * NpcModelData.POS_UNIT * 0.5F;
        // 顺序即遮挡：先烟（场景光），再火光（全亮、往镜头挪 0.02 格防同深度打架）
        layer(poseStack, bufferSource, smokeTexture, smoke, age, light, 0.0F, half);
        layer(poseStack, bufferSource, flashTexture, flash, age, LightTexture.FULL_BRIGHT, 0.02F, half);
    }

    private static void layer(PoseStack poseStack, MultiBufferSource bufferSource,
                              ResourceLocation texture, FrameTex frames,
                              float age, int light, float z, float half) {
        if (texture == null || frames == null || frames.period() <= 0.0F) {
            return;
        }
        if (age < 0.0F || age >= frames.period()) {
            return;
        }
        float v0 = frames.vOffset(age);
        float v1 = v0 + 1.0F / frames.frames();
        PoseStack.Pose entry = poseStack.last();
        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(texture));
        // 顶点色 alpha 给满：透明度全部来自贴图（说明.md 第四节第 5 条）
        quad(vc, entry, light, -half, half, z, 0.0F, v0);
        quad(vc, entry, light, half, half, z, 1.0F, v0);
        quad(vc, entry, light, half, -half, z, 1.0F, v1);
        quad(vc, entry, light, -half, -half, z, 0.0F, v1);
    }

    private static void quad(VertexConsumer vc, PoseStack.Pose entry, int light,
                             float x, float y, float z, float u, float v) {
        vc.addVertex(entry, x, y, z)
                .setColor(255, 255, 255, 255)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light)
                .setNormal(entry, 0.0F, 0.0F, 1.0F);
    }
}
