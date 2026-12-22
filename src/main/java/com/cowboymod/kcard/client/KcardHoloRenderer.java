package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardCatalog;
import com.cowboymod.kcard.KcardVariant;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * K卡闪卡绘制核心（世界路径与展示界面共用同一份；抽自 {@link KcardItemRenderHook}，几何/面序/GL 纪律零改写）。
 *
 * <p>几何：2:3 薄卡（顶点坐标 x∈[0,1]，y∈[-0.25,1.25] 居中于 0.5，厚 0.02），
 * 正面朝 <b>+Z</b>（与网站模型同构：观察者在 +Z 侧）。
 *
 * <p>uView 由调用方传入——两条路径语义不同、各自正确：
 * 世界路径（透视相机）用 {@link #viewFromWorldPose}；展示界面（正交相机，无相机位置语义）用
 * {@link #viewFromLocalToScreen}。二者在死正处同为 (0,0,1)（与网站死正烘焙一致）。
 *
 * <p>深度策略：绘制时深度测试开 + 写深度，正/背面遮挡由硬件深度解决（三个 pass 顺序与世界路径一致）。
 * GUI 批次自身不测深度（{@code GuiGraphics.flush()} = 关深度→endBatch→开深度，字节码实证），
 * 且 GameRenderer 在 Screen 渲染前已清深度缓冲，故我们的深度写入对后续 GUI 元素无害。
 */
public final class KcardHoloRenderer {
    private KcardHoloRenderer() {}

    private static final float THICK = 0.02f;
    private static final float ZF = 0.5f - THICK / 2f;
    private static final float ZB = 0.5f + THICK / 2f;
    private static final float YT = 1.25f;
    private static final float YB = -0.25f;

    // 顶点 8 分量：x y z u v nx ny nz（UV 已按游戏约定：v=0 = 贴图顶行，与网站 vUv 顶下坐标一致）
    // 正面在 z=ZB（+Z 侧，朝观众）；从 +Z 侧看 u=0 在观察者左侧 → 文字正向不镜像。
    private static final float[][] FRONT = {
        {0, YT, ZB, 0, 0, 0, 0, 1}, {0, YB, ZB, 0, 1, 0, 0, 1},
        {1, YB, ZB, 1, 1, 0, 0, 1}, {1, YT, ZB, 1, 0, 0, 0, 1}};
    private static final float[][] BACK = {
        {1, YT, ZF, 0, 0, 0, 0, -1}, {1, YB, ZF, 0, 1, 0, 0, -1},
        {0, YB, ZF, 1, 1, 0, 0, -1}, {0, YT, ZF, 1, 0, 0, 0, -1}};
    private static final float[][] EDGE_TOP = {
        {0, YT, ZB, 0, 0, 0, 1, 0}, {1, YT, ZB, 1, 0, 0, 1, 0},
        {1, YT, ZF, 1, 1, 0, 1, 0}, {0, YT, ZF, 0, 1, 0, 1, 0}};
    private static final float[][] EDGE_BOTTOM = {
        {1, YB, ZB, 0, 0, 0, -1, 0}, {0, YB, ZB, 1, 0, 0, -1, 0},
        {0, YB, ZF, 1, 1, 0, -1, 0}, {1, YB, ZF, 0, 1, 0, -1, 0}};
    private static final float[][] EDGE_LEFT = {
        {0, YB, ZB, 0, 0, 1, 0, 0}, {0, YT, ZB, 1, 0, 1, 0, 0},
        {0, YT, ZF, 1, 1, 1, 0, 0}, {0, YB, ZF, 0, 1, 1, 0, 0}};
    private static final float[][] EDGE_RIGHT = {
        {1, YT, ZB, 0, 0, -1, 0, 0}, {1, YB, ZB, 1, 0, -1, 0, 0},
        {1, YB, ZF, 1, 1, -1, 0, 0}, {1, YT, ZF, 0, 1, -1, 0, 0}};

    /**
     * 动态全息绘制（立即绘制；GL 状态快照/恢复，结束不影响调用方批次）。
     *
     * @param view  观察方向在卡片本地空间的单位向量（正对 = (0,0,1)）
     * @param swing 是否叠加死正自动缓摆（世界路径=GUI/第一人称；展示界面=开——静止时箔层/星点也活着）
     * @param edgeStrips 是否绘制四条 0.02 厚侧边条。世界路径（手持/掉落/展示框）保持 true；
     *                   展示界面传 false——斜角度下侧边条会以一条无图案的灰色宽板露出（金属边公式
     *                   在 GUI 光照下呈深灰），压在卡缘像一层遮罩；正/背面本身在斜角度下只余一条
     *                   细边线，观感即真实薄卡边缘。
     */
    public static void drawHolo(PoseStack pose, KcardVariant v, ResourceLocation front, ResourceLocation back,
                                Vector3f view, boolean swing, int light, int overlay, boolean edgeStrips) {
        ShaderInstance shader = KcardClient.shader();
        if (shader == null) return;

        // 特效层三态分派（10-10 批次九，实例级 fx）：
        //  · fx=star/dot（三代传说掷出）：per-kind 专属层 → 纯加色叠加（uFxAdd，不参与 Δ——
        //    三代烘焙底图不含 fx，走旧代 un-mix 会在漂移后留下暗影残迹）；旧代 un-mix 关闭。
        //  · fx 空 + 旧代(hasFx)：共用/专属星野 → 原 Δ un-mix/re-mix 路径（逐位零行为变化）。
        //  · fx 空 + 三代无特效：不着任何星野层（网站 uHasFx=0 同口径），程序化星光也关。
        // unit3 恒绑有效贴图防未定义采样（无 fx 时绑正面图；采样值被开关乘 0，无副作用）。
        String fxKind = v.fx();
        ResourceLocation fx = KcardTextures.fx(v);
        float hasFx = (fxKind.isEmpty() && fx != null) ? 1f : 0f;   // 旧代 un-mix 路径开关
        float fxAdd = (!fxKind.isEmpty() && fx != null) ? 1f : 0f;  // 掷出特效纯加色开关

        shader.safeGetUniform("uTime").set(KcardClient.timeSeconds());
        shader.safeGetUniform("uFoil").set(KcardClient.foil(v.finish()));
        shader.safeGetUniform("uFinish").set(KcardClient.finishId(v.finish()));
        shader.safeGetUniform("uBackStyle").set(KcardClient.backStyle(v.back()));
        shader.safeGetUniform("uView").set(view.x, view.y, view.z);
        shader.safeGetUniform("uSwing").set(swing ? 1f : 0f);
        shader.safeGetUniform("uFxAdd").set(fxAdd);
        // 程序化星光层（10-10 用户口径）：旧代恒开（保持观感）；三代「星芒」实例开 = 一闪一闪；
        // 光点实例关（光点 = 贴图层自身缓慢飘动，无需叠加闪烁星）；无特效实例全关。
        shader.safeGetUniform("uProceduralStars").set(
            KcardVariant.FX_STAR.equals(fxKind) || (fxKind.isEmpty() && hasFx > 0f) ? 1f : 0f);
        // 星点/星野漂移：旧代跟 config（可关）；三代「光点」必漂（缓慢飘动）、「星芒」纯闪不漂。
        shader.safeGetUniform("uDrift").set(
            KcardVariant.FX_STAR.equals(fxKind) ? 0f
                : KcardVariant.FX_DOT.equals(fxKind) ? 1f
                : (KcardClient.starDriftEnabled() ? 1f : 0f));
        setExclusiveUniforms(shader, v.cardId());

        // 立即绘制绕开 RenderType 状态机：自己管面剔除/混合/深度/着色器颜色/贴图，结束后全部复位。
        // 世界路径下新设值与批次残余相同（零行为变化）；展示界面（GUI）下则是必需的显式化。
        boolean cullWas = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean blendWas = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean depthWas = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean maskWas = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        float[] colorWas = RenderSystem.getShaderColor().clone();
        ShaderInstance prev = RenderSystem.getShader();
        int prevTex0 = RenderSystem.getShaderTexture(0);
        int prevTex1 = RenderSystem.getShaderTexture(1);
        int prevLightTex = RenderSystem.getShaderTexture(2);
        int prevFxTex = RenderSystem.getShaderTexture(3);
        RenderSystem.disableCull();
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        try {
            RenderSystem.setShader(() -> shader);
            // 光图/overlay 必须自己接管：vsh 用 texelFetch 采样 Sampler2/Sampler1。
            // 世界路径靠批次残余（Lightmap/Overlay state shard 已绑过）；GUI 路径没有残余，必须显式绑。
            Minecraft.getInstance().gameRenderer.lightTexture().turnOnLightLayer();
            Minecraft.getInstance().gameRenderer.overlayTexture().setupOverlayColor();
            RenderSystem.setShaderTexture(3, fx != null ? fx : front);
            pass(pose, shader, front, 0f, 0.5f, hasFx, light, overlay, FRONT);
            pass(pose, shader, back, 1f, 0.5f, 0f, light, overlay, BACK);
            if (edgeStrips) {
                pass(pose, shader, front, 2f, 0f, 0f, light, overlay, EDGE_TOP, EDGE_BOTTOM, EDGE_LEFT, EDGE_RIGHT);
            }
            // 特效徽标（右上角「星芒/光点」，网站 viewer 同位）：仅掷出实例。画在正面之后（贴面前
            // 0.002），背面视角被硬件深度自然遮挡；着色器/贴图/混合/深度掩码都由 finally 统一复位。
            // 静态回退路径（drawStatic）不画徽标——该路径本就不含全息特效层，属降级共识。
            if (!fxKind.isEmpty()) {
                drawBadge(pose, v, fxKind);
            }
        } finally {
            RenderSystem.setShaderColor(colorWas[0], colorWas[1], colorWas[2], colorWas[3]);
            RenderSystem.setShaderTexture(0, prevTex0);
            RenderSystem.setShaderTexture(1, prevTex1);
            RenderSystem.setShaderTexture(2, prevLightTex);
            RenderSystem.setShaderTexture(3, prevFxTex);
            RenderSystem.depthMask(maskWas);
            if (depthWas) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            if (cullWas) RenderSystem.enableCull();
            if (blendWas) RenderSystem.enableBlend();
            else RenderSystem.disableBlend();
            if (prev != null) RenderSystem.setShader(() -> prev);
        }
    }

    /**
     * 世界路径视角：相机在卡片本地空间的位置向量（原 viewVector 语义，勿改——手持/GUI 物品行为以它标定）。
     * 几何已 180°Y 翻转对齐原版平面物品（正面法线 +Z、观察者右 = +X），与网站视角系完全同构，故为恒等映射。
     */
    public static Vector3f viewFromWorldPose(PoseStack pose) {
        Matrix4f mv = new Matrix4f(pose.last().pose());
        Vector3f cam = mv.invert().transformPosition(new Vector3f());
        Vector3f view = new Vector3f(cam.x, cam.y, cam.z);
        if (view.lengthSquared() < 1e-8f) return new Vector3f(0f, 0f, 1f);
        return view.normalize();
    }

    /**
     * 展示界面视角（正交相机无相机位置语义）：GUI 观察方向 (0,0,1) 经姿态逆变换回卡片本地空间。
     * 死正（姿态链只含中心平移/缩放/反射）恒为 (0,0,1) → Δ≡0，屏内即网站死正烘焙图。
     */
    public static Vector3f viewFromLocalToScreen(PoseStack pose) {
        Vector3f dir = new Matrix4f(pose.last().pose()).invert().transformDirection(new Vector3f(0f, 0f, 1f));
        if (dir.lengthSquared() < 1e-8f) return new Vector3f(0f, 0f, 1f);
        return dir.normalize();
    }

    /**
     * 专属炫彩（uFinish≈4，三代「青苹果」）的膜/边环 uniform + 全体卡的星光色 —— 装配逐行照网站 viewer：
     * {@code uExColor=color||白；uExColor2=color2||color；edge=config.edge||[color||#23232a, color2||color||#c0392b]；
     * uEdgeA~D 逐位（B 缺位回退 A；C/D 缺位用网站初值 #f5f3f7/#3fae4a）；
     * uEdgeCount=len>=4?4:len==2?2:3}。
     * 非炫彩卡 / 旧 catalog 无配色块 → 全部写网站 uniform 初值（uFinish&lt;3.5 时着色器不读这些槽，死值无害）。
     * uStarColor（10-10 星光批）游戏侧自定、与网站无涉：rim→edge→color/color2 首个非近黑，旧代卡暖金（见 {@link #pickStarColor}）。
     * 网站另有 uExMix（color2 存在=1）——shader 里零使用，故不实现；角色轮廓 rim（uRim 四槽 + uRimCount）——
     * shader 侧未声明（依赖网站 tSubject 遮罩层，本批省略，轮廓已烙进烘焙图），此处不写。
     */
    private static void setExclusiveUniforms(ShaderInstance shader, String cardId) {
        KcardCatalog.Exclusive ex = KcardCatalog.exclusive(cardId);
        String c1 = ex != null ? ex.color() : null;
        String c2 = ex != null && ex.color2() != null ? ex.color2() : c1;
        setColorUniform(shader, "uExColor", c1);
        setColorUniform(shader, "uExColor2", c2);
        String[] edge = ex != null && ex.edge() != null && ex.edge().length > 0 ? ex.edge() : null;
        if (edge == null) {
            edge = new String[]{c1 != null ? c1 : "#23232a", c2 != null ? c2 : "#c0392b"};
        }
        setColorUniform(shader, "uEdgeA", edge[0]);
        setColorUniform(shader, "uEdgeB", edge.length > 1 ? edge[1] : edge[0]);
        setColorUniform(shader, "uEdgeC", edge.length > 2 ? edge[2] : "#f5f3f7");
        setColorUniform(shader, "uEdgeD", edge.length > 3 ? edge[3] : "#3fae4a");
        // 网站初值 uEdgeCount=3（非炫彩卡保持 3；有配色但无 edge 的卡按网站回退长度 2 计）
        shader.safeGetUniform("uEdgeCount").set(
            ex == null ? 3f : edge.length >= 4 ? 4f : edge.length == 2 ? 2f : 3f);
        // 星光色（10-10）：角色描边 rim（多色取首个非近黑）→ 边缘 edge 同法 → 配色 color/color2
        // → 全无（旧代卡）暖金 #ffe29e（= 网站旧代星野点 rgb(255,226,158) 同值）。
        setColorUniform(shader, "uStarColor", pickStarColor(ex));
    }

    /** 星光兜底色：暖金（与网站旧代 effects 星野点 rgb(255,226,158) 同值）。 */
    private static final String STAR_GOLD = "#ffe29e";

    /** 星光色推导（用户口径 10-10）：rim 首个非近黑 → edge 首个非近黑 → color → color2 → 暖金。 */
    private static String pickStarColor(KcardCatalog.Exclusive ex) {
        if (ex != null) {
            String c = firstNonBlack(ex.rim());
            if (c == null) c = firstNonBlack(ex.edge());
            if (c == null && !isNearBlack(ex.color())) c = ex.color();
            if (c == null && !isNearBlack(ex.color2())) c = ex.color2();
            if (c != null) return c;
        }
        return STAR_GOLD;
    }

    private static String firstNonBlack(String[] arr) {
        if (arr == null) return null;
        for (String s : arr) {
            if (!isNearBlack(s)) return s;
        }
        return null;
    }

    /** 近黑判定：通道最大值 &lt; 0.22（与网站 rimLight 判黑阈值一致）。null / 非法色值 → 不可用。 */
    private static boolean isNearBlack(String hex) {
        if (hex == null) return true;
        try {
            int v = Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16);
            int m = Math.max(Math.max((v >> 16) & 0xFF, (v >> 8) & 0xFF), v & 0xFF);
            return m < 56;   // 0.22 * 255 ≈ 56
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** #RRGGBB → 0~1 三元组写 uniform；null / 非法色值 → 白（网站 new Color 默认白）。 */
    private static void setColorUniform(ShaderInstance shader, String name, String hex) {
        float r = 1f, g = 1f, b = 1f;
        if (hex != null) {
            try {
                int v = Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16);
                r = ((v >> 16) & 0xFF) / 255f;
                g = ((v >> 8) & 0xFF) / 255f;
                b = (v & 0xFF) / 255f;
            } catch (RuntimeException ignored) {
                // 非法色值 → 白（与网站 new THREE.Color 失败默认一致）
            }
        }
        shader.safeGetUniform(name).set(r, g, b);
    }

    private static void pass(PoseStack pose, ShaderInstance shader, ResourceLocation tex,
                             float passId, float alphaCut, float hasFx, int light, int overlay, float[][]... quads) {
        shader.safeGetUniform("uPass").set(passId);
        shader.safeGetUniform("uAlphaCut").set(alphaCut);
        shader.safeGetUniform("uHasFx").set(hasFx);
        RenderSystem.setShaderTexture(0, tex);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        PoseStack.Pose entry = pose.last();
        for (float[][] quad : quads) {
            for (float[] p : quad) {
                bb.addVertex(entry, p[0], p[1], p[2])
                    .setColor(255, 255, 255, 255)
                    .setUv(p[3], p[4])
                    .setOverlay(overlay)
                    .setLight(light)
                    .setNormal(entry, p[5], p[6], p[7]);
            }
        }
        MeshData mesh = bb.buildOrThrow();
        BufferUploader.drawWithShader(mesh);
    }

    // ---- 特效徽标（10-10 批次九：三代传说掷出星芒/光点，右上角字标，对齐网站 viewer） ----

    /** 网站 viewer 徽标锚点：右对齐 x=954/1024、顶边 y=44/1536（画布→本地单位换算 = 1024px/单位）。 */
    private static final float BADGE_RIGHT = 954f / 1024f;
    private static final float BADGE_TOP = YT - 44f / 1024f;   // 1.25 − 44×(1.5/1536)
    private static final float BADGE_Z = ZB + 0.002f;
    /** 网站徽标金色（非炫彩）；炫彩卡 = 专属提亮色（catalog accent 预计算），无配色兜底同网站。 */
    private static final String BADGE_GOLD = "#f4d087";
    private static final String BADGE_ACCENT_FALLBACK = "#c9a24a";

    /**
     * 徽标四角贴片：position_tex_color 立即绘制（无光照、顶点色染色、混合开、不写深度）。
     * 贴图 = 白色字面 + 深色描边（tools/make_kcard_textures.py 生成），染色后描边仍近黑 →
     * 任意底色上可读；专属炫彩卡用网站 exclusiveAccentColor 同值的提亮色。
     */
    private static void drawBadge(PoseStack pose, KcardVariant v, String kind) {
        KcardTextures.Badge badge = KcardTextures.badge(kind);
        if (badge == null) return;
        ShaderInstance sh = GameRenderer.getPositionTexColorShader();
        if (sh == null) return;

        float x1 = BADGE_RIGHT;
        float y1 = BADGE_TOP;
        float x0 = x1 - badge.wUnits();
        float y0 = y1 - badge.hUnits();

        String hex = BADGE_GOLD;
        if ("exclusive".equals(v.finish())) {
            KcardCatalog.Exclusive ex = KcardCatalog.exclusive(v.cardId());
            hex = ex != null && ex.accent() != null ? ex.accent() : BADGE_ACCENT_FALLBACK;
        }
        float r = 1f, g = 1f, b = 1f;
        try {
            int c = Integer.parseInt(hex.startsWith("#") ? hex.substring(1) : hex, 16);
            r = ((c >> 16) & 0xFF) / 255f;
            g = ((c >> 8) & 0xFF) / 255f;
            b = (c & 0xFF) / 255f;
        } catch (RuntimeException ignored) {
            // 非法色值 → 白（与 setColorUniform 同规）
        }

        RenderSystem.setShader(() -> sh);
        RenderSystem.setShaderTexture(0, badge.tex());
        RenderSystem.enableBlend();       // 贴图 alpha 混底；混合参数用系统默认 SRC_ALPHA/ONE_MINUS
        RenderSystem.depthMask(false);    // 只测深度不写：不与后续绘制抢深度缓冲

        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        PoseStack.Pose entry = pose.last();
        // 顶行 v=0 与正面贴图同约定；x0..x1 = 字面右对齐 954 向左展开
        bb.addVertex(entry, x0, y1, BADGE_Z).setColor(r, g, b, 1f).setUv(0f, 0f);
        bb.addVertex(entry, x1, y1, BADGE_Z).setColor(r, g, b, 1f).setUv(1f, 0f);
        bb.addVertex(entry, x1, y0, BADGE_Z).setColor(r, g, b, 1f).setUv(1f, 1f);
        bb.addVertex(entry, x0, y0, BADGE_Z).setColor(r, g, b, 1f).setUv(0f, 1f);
        BufferUploader.drawWithShader(bb.buildOrThrow());
    }

    // ---- 静态回退路径：entityCutoutNoCull 手绘正反两面（照 WebsiteSceneRenderer 先例） ----

    public static void drawStatic(PoseStack pose, MultiBufferSource buffers, ResourceLocation front,
                                  ResourceLocation back, int light, int overlay) {
        PoseStack.Pose entry = pose.last();
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(front));
        putQuad(vc, entry, light, overlay, FRONT);
        vc = buffers.getBuffer(RenderType.entityCutoutNoCull(back));
        putQuad(vc, entry, light, overlay, BACK);
    }

    private static void putQuad(VertexConsumer vc, PoseStack.Pose entry, int light, int overlay, float[][] quad) {
        for (float[] p : quad) {
            vc.addVertex(entry, p[0], p[1], p[2])
                .setColor(255, 255, 255, 255)
                .setUv(p[3], p[4])
                .setOverlay(overlay)
                .setLight(light)
                .setNormal(entry, p[5], p[6], p[7]);
        }
    }
}
