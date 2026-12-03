package com.kghua.npcai.client.renderer;

import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.client.KcardClient;
import com.cowboymod.kcard.client.KcardHoloRenderer;
import com.cowboymod.kcard.client.KcardTextures;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.KcardCabinetData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/**
 * 展示柜动态内容绘制（10-06 展示柜重置）：按烘焙锚点画「展示中的卡」与「持有者金色铭牌」。
 *
 * <p>数据源 = {@link KcardCabinetData} 的 {@code # slot}/{@code # plate} 锚点（模型局部坐标，
 * 单位=格），本类不做任何坐标换算——调用方（世界 BER {@link KcardCabinetRenderer} /
 * 界面 {@code KcardCabinetPanel}）自行把 poseStack 摆到「方块中心底面 + 朝向」即可。
 *
 * <p>关键约定（照 M5.5 先例）：
 * <ul>
 *   <li><b>动态全息优先</b>（10-06 用户：「展示柜中的卡也要星光缓动 + 不同角度下的光效，跟手持卡片
 *       一样」）：与手持/掉落/展示屏同一核心 {@link KcardHoloRenderer#drawHolo}（同着色器/几何/
 *       pass/GL 纪律）——星点闪烁/漂移由 uTime/uDrift 驱动、角度光效由 uView+光照驱动。摆位链 =
 *       锚点平移 → 等比缩放（全息几何宽 1.0 × 高 1.5〔2:3〕，锚点 w×h 满足 h/w≡1.5 烘焙不变量
 *       → 缩放因子取 w）→ 几何中心 (0.5,0.5,0.5) 归零。视角按上下文区分：世界 BER 用
 *       {@link KcardHoloRenderer#viewFromWorldPose}（相机相对模型视矩阵，与物品世界路径同构）、
 *       GUI 面板用 {@link KcardHoloRenderer#viewFromLocalToScreen}（正交无相机位置语义）；
 *       swing 跟随客户端配置（展示语境静止观看时箔层/星点也活着，同手持第一人称）；
 *       光照 FULL_BRIGHT（柜内常亮）；edgeStrips=true（世界路径同款薄卡侧边条，死正不可见）。
 *       动态不可用（着色器未就绪/配置关闭/素材缺失）/绘制异常 → 落到下面的静态双面 quad
 *       （per-slot try/catch + {@link KcardClient#reportRenderFailure} 熔断，绝不炸全局渲染）；</li>
 *   <li>静态回退的正/背面 = {@code entityTranslucent}（1.21.1 实证：NO_CULL + 不写深度），
 *       正/背面各偏 ±0.002 格防 z-fight；背面顶点序镜像（u 沿观察者右侧），两面都正读；</li>
 *   <li>绘制顺序：先背面、后正面、再铭牌；相对柜台玻璃仍是「卡片先、玻璃后」——
 *       由调用方把本类调用插在玻璃组请求之前保证（玻璃最后画才正确混合）；</li>
 *   <li>光照 = FULL_BRIGHT（与旧版「柜内卡片常亮」一致，夜里也看得清）；</li>
 *   <li>铭牌 = <b>不透明炭黑底</b>（cutout 渲染，无色序风险：cutout 缓冲在「实体本体先于其名牌」
 *       链上必然早于文字缓冲，构造性保证底先于字；旧版 entityTranslucent 底会因缓冲首次
 *       使用顺序晚于文字而把金字罩暗 = 10-06「有字形但黑/暗」根因）+ 金色 gameId 世界字三层：
 *       SEE_THROUGH 暗晕（亮背景防糊）+ SEE_THROUGH 亮金（必亮兜底，免疫深度/光照/顺序）
 *       + NORMAL 亮金主层（照 CerebellumBoardRenderer 先例）；
 *       字号自适应：先按铭牌高 80% 定基准，再按宽度 98% 收窄（长 id 不溢卡）。</li>
 * </ul>
 */
public final class KcardCabinetSlotDraw {

    private KcardCabinetSlotDraw() {}

    /** 卡面/卡背相对锚点平面的偏移（格；正面前、背面后，防 z-fight）。 */
    private static final float FACE_OFFSET = 0.002f;

    /** 铭牌底色（白贴图 × 顶点色）：不透明炭黑（α=1 → cutout 通过、写深度）—— 金字衬底。 */
    private static final float PLATE_R = 0.08f;
    private static final float PLATE_G = 0.08f;
    private static final float PLATE_B = 0.08f;
    private static final float PLATE_A = 1f;

    /** 铭牌底色用的白色贴图（柜体同款，烘焙脚本生成的 8×8 纯白）。 */
    public static final ResourceLocation WHITE_TEX = ResourceLocation.fromNamespaceAndPath(
        NpcAiMod.MOD_ID, "textures/block/kcard_cabinet_white.png");

    /** 主层字色：亮金色（10-06 实机反馈「字体变成金色亮色」——由旧暗金 E8B64C 提亮）。 */
    private static final int GOLD = 0xFFFFD75E;
    /** 暗晕层（SEE_THROUGH）：半透明黑，防亮背景上金字糊掉。 */
    private static final int HALO = 0x48000000;
    /** 铭牌整体上移量（格；10-06 实机反馈「展示玩家的名称往上调整一点」；≈铭牌高的 28%）。 */
    private static final float PLATE_Y_NUDGE = 0.02f;

    /**
     * 画一张展示中的卡：动态全息优先（见类注释），不可用则静态双面 quad 回退。
     *
     * @param poseStack    已摆到展示柜局部坐标系的栈（世界 BER 或界面 pose 链）
     * @param bufferSource 取值处的缓冲源（仅静态回退路径使用；动态路径立即绘制）
     * @param a            展示位锚点（{@link KcardCabinetData.Model#slots()} 的对应项）
     * @param worldView    true=世界 BER（透视相机 → viewFromWorldPose）；
     *                     false=GUI 面板（正交、无相机位置语义 → viewFromLocalToScreen）
     */
    public static void drawSlot(PoseStack poseStack, MultiBufferSource bufferSource,
                                KcardCabinetData.Anchor a, String cardId, String finish, String back,
                                String fx, boolean worldView) {
        // —— 动态全息优先（与手持/展示屏同一核心；参数取舍见类注释）——
        if (KcardClient.dynamicEnabled() && KcardClient.shader() != null) {
            KcardVariant v = new KcardVariant(cardId, finish, back, fx);
            ResourceLocation frontTex = KcardTextures.front(v);
            if (frontTex != null) {
                ResourceLocation backTex = KcardTextures.back(back);
                if (backTex == null) backTex = frontTex;   // 与手持路径同规：背面缺失用正面
                boolean ok = false;
                poseStack.pushPose();
                try {
                    poseStack.translate(a.cx, a.cy, a.cz);
                    poseStack.scale(a.w, a.w, a.w);        // 几何 1.0×1.5（2:3）＝锚点 w×h（h/w≡1.5）
                    poseStack.translate(-0.5f, -0.5f, -0.5f); // 几何中心 (0.5,0.5,0.5) 归零
                    KcardHoloRenderer.drawHolo(poseStack, v, frontTex, backTex,
                        worldView ? KcardHoloRenderer.viewFromWorldPose(poseStack)
                                  : KcardHoloRenderer.viewFromLocalToScreen(poseStack),
                        KcardClient.swingEnabled(),            // 展示语境：静止也有缓摆（同展示屏）
                        LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                        true);                                 // 世界路径同款侧边条（死正不可见）
                    ok = true;
                } catch (Throwable t) {
                    KcardClient.reportRenderFailure(t);        // 熔断：连续异常本局回退静态
                } finally {
                    poseStack.popPose();
                }
                if (ok) return;
            }
        }

        // —— 静态回退（动态不可用/素材缺失/异常；原路径逐字保留）——
        float hw = a.w / 2f;
        float hh = a.h / 2f;
        PoseStack.Pose entry = poseStack.last();

        // 背面（facing −z；顶点序镜像，从柜后看也正读）
        ResourceLocation backTex = KcardTextures.back(back);
        if (backTex != null) {
            VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(backTex));
            quad(vc, entry, a, hw, hh, a.cz - FACE_OFFSET, false);
        }
        // 正面（facing +z，对着玻璃门）
        ResourceLocation frontTex = KcardTextures.front(new KcardVariant(cardId, finish, back, fx));
        if (frontTex != null) {
            VertexConsumer vc = bufferSource.getBuffer(RenderType.entityTranslucent(frontTex));
            quad(vc, entry, a, hw, hh, a.cz + FACE_OFFSET, true);
        }
    }

    /**
     * 画一块金色铭牌（深色底 + 持有者 gameId 世界字）。锚点保证铭牌恒在卡片底边之下 → 不遮挡卡片。
     *
     * @param owner 租用者 gameId（空串 = 不画）
     */
    public static void drawPlate(PoseStack poseStack, MultiBufferSource bufferSource,
                                 KcardCabinetData.Anchor a, String owner) {
        if (owner == null || owner.isEmpty()) return;
        // 10-06 实机反馈：铭牌（底色 + 文字）整体上移一点——平移整个局部坐标系，
        // 底 quad 与文字矩阵都从 poseStack.last() 取，同受益。
        poseStack.pushPose();
        poseStack.translate(0f, PLATE_Y_NUDGE, 0f);
        float hw = a.w / 2f;
        float hh = a.h / 2f;
        PoseStack.Pose entry = poseStack.last();

        // 不透明炭黑底（白贴图 × 炭黑顶点色；cutout 渲染 = 缓冲插入必早于文字缓冲，
        // 且 α=1 写深度 → 金字有正规衬底、不再出现「半透明底后画罩暗金字」）
        VertexConsumer vc = bufferSource.getBuffer(RenderType.entityCutoutNoCull(WHITE_TEX));
        quad(vc, entry, a, hw, hh, a.cz, true,
            PLATE_R, PLATE_G, PLATE_B, PLATE_A);

        // 金字：先按高度基准、再按宽度收窄（长 id 不溢出铭牌）
        Font font = Minecraft.getInstance().font;
        Component text = Component.literal(owner);
        int tw = font.width(text);
        float scaleH = a.h * 0.80f / 9f;                      // 字体行高 9px → 占铭牌高 80%
        float scaleW = (a.w * 0.98f) / Math.max(1, tw);       // 宽度上限 98%
        float s = Math.min(scaleH, scaleW);
        Matrix4f m = new Matrix4f(poseStack.last().pose())
            .translate(a.cx, a.cy, a.cz + FACE_OFFSET)       // 铭牌面前 0.002 格
            .scale(s, -s, s);                                // 字体 y 向下 → 翻 y
        float x = -tw / 2f;
        float y = -4.5f;                                     // 行高 9px 的中心对齐
        font.drawInBatch(text, x, y, HALO, false, m, bufferSource,
            Font.DisplayMode.SEE_THROUGH, 0, LightTexture.FULL_BRIGHT);
        font.drawInBatch(text, x, y, GOLD, false, m, bufferSource,
            Font.DisplayMode.SEE_THROUGH, 0, LightTexture.FULL_BRIGHT);
        font.drawInBatch(text, x, y, GOLD, false, m, bufferSource,
            Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        poseStack.popPose();
    }

    /**
     * 一个面向 +z（front=true）或 −z（front=false）的四边形。
     * 背面顶点序镜像（u 沿观察者右侧）→ 两面都正读；白色彩色/彩色皆走同一路径。
     */
    private static void quad(VertexConsumer vc, PoseStack.Pose entry, KcardCabinetData.Anchor a,
                             float hw, float hh, float z, boolean front,
                             float r, float g, float b, float alpha) {
        float nz = front ? 1f : -1f;
        float x0 = a.cx - hw;
        float x1 = a.cx + hw;
        float y0 = a.cy - hh;
        float y1 = a.cy + hh;
        if (front) {
            // TL → TR → BR → BL（从 +z 看：x 向右 = 观察者右）
            vertex(vc, entry, x0, y1, z, 0f, 0f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x1, y1, z, 1f, 0f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x1, y0, z, 1f, 1f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x0, y0, z, 0f, 1f, r, g, b, alpha, 0f, 0f, nz);
        } else {
            // 镜像：u=0 从 x1 侧起（观察者在 −z 侧时其右 = −x）
            vertex(vc, entry, x1, y1, z, 0f, 0f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x0, y1, z, 1f, 0f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x0, y0, z, 1f, 1f, r, g, b, alpha, 0f, 0f, nz);
            vertex(vc, entry, x1, y0, z, 0f, 1f, r, g, b, alpha, 0f, 0f, nz);
        }
    }

    private static void quad(VertexConsumer vc, PoseStack.Pose entry, KcardCabinetData.Anchor a,
                             float hw, float hh, float z, boolean front) {
        quad(vc, entry, a, hw, hh, z, front, 1f, 1f, 1f, 1f);
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose entry, float x, float y, float z,
                               float u, float v, float r, float g, float b, float a,
                               float nx, float ny, float nz) {
        vc.addVertex(entry, x, y, z)
            .setColor(r, g, b, a)
            .setUv(u, v)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(LightTexture.FULL_BRIGHT)
            .setNormal(entry, nx, ny, nz);
    }
}
