package com.cowboymod.knife.client;

import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第一人称「自定义手持皮肤」的骨骼渲染器（一一刃 / 一一圣刃共用，3.4.72）。
 *
 * <p><b>摆放口径 = 作者模型自己的空间，不再自己编相机位置</b>。作者是在<b>标准玩家骨架</b>里
 * 摆的：Right Arm 枢轴 (5,22,0) px、脚在 y=0、正面 −z、站姿眼睛 1.62 格。第一人称的
 * 相机就坐在眼睛上，所以把模型从「站姿作者空间」换算到相机空间只差一个常量平移：
 * <pre>
 *   p_cam = p_model − 1.62
 * </pre>
 * 相机空间（{@code renderHandsWithItems} 的 PoseStack）：原点在眼睛、+x 向右、+y 向上、−z 为视线。
 *
 * <p><b>为什么不能用 {@code player.getEyeHeight()}</b>（3.4.79 修复用户实机 bug）：
 * 这个眼高是<b>当前姿势/体型</b>的——潜行 1.27、游泳/滑翔 0.4、体型被缩小时还会乘
 * {@code generic.scale}；而作者的骨架和动画永远是<b>站姿、全尺寸</b>的。平移量一小
 * （例如潜行 1.62→1.27），整具模型就被抬到镜头前 0.35 格：手臂和球棒糊满屏幕，路都看不见；
 * 体型缩小时更糟（抬高 1.62·(1−s) 格）。所以这里恒用<b>站姿眼高常量</b>——
 * 站姿时与 3.4.78 完全一致，潜行/游泳/缩小时视角模型相对相机不动，和原版第一人称手感相同。
 *
 * <p>体型缩放<b>刻意不乘进去</b>：以相机为原点做等比缩放不改变投影画面（x/z 比值不变），
 * 只会把模型推近近裁剪面（0.05）导致手臂被裁掉。原版第一人称手也不随 {@code generic.scale} 变化。
 *
 * <p>3.4.68 曾把整把刀单独提到一个「viewmodel 位」（{@code T(0.26,−0.12,−0.55)·Rz(−30)·Rx(−90)·S(1.15)}）
 * ——那是按原版物品的手感猜的位置，跟作者的动画对不上（刀被压成一条正对镜头的细条、
 * 又小又偏），用户 2026-11-03 明确指出「不是我动画中跟玩家对应的位置」，故整段废弃。
 *
 * <p><b>手臂</b>：作者的原话是「手臂也算在动画里，要与刀相搭配」，所以手臂和武器一起画、
 * 用同一条骨骼动画。作者手臂用的是他自己的皮肤贴图（模型里嵌的那张 64×64），只是占位；
 * 运行时换成<b>玩家自己的皮肤</b>（{@link AbstractClientPlayer#getSkin()} 的
 * {@code texture()}），这样第一人称看到的就是「你的手臂在按作者的动画挥刀」。
 * 皮肤分里层/外层（袖子外套），两层都画；手臂模型也分 classic(4px)/slim(3px) 两套，
 * 按玩家皮肤的模型二选一。<b>左右手都是同一套规则</b>（一一圣刃双手握棒）。
 *
 * <p>逐帧贴图（表情卡 / 刀身长条 / 特效）由 {@link ViewmodelSkin#animatedTextures()} 声明，
 * 这里按 {@link FrameTex#vOffset(double)} 加 v 偏移；没声明的贴图偏移恒为 0。
 *
 * <p>其余求值规则与 {@code NpcModelRenderer} 完全一致（同一套
 * {@link NpcModelData#sampleTrack} / {@code rotationZYX} / {@link NpcModelData#POS_UNIT}）。
 */
public final class YiyiKnifeRenderer {

    /**
     * 手臂组标识位（{@link #armVariant} 的返回值）。
     *
     * <p>★ {@link #ARM_NONE} 必须是**负数**：classic 里层右臂的掩码正好是 0
     * （既不 slim 也不是外层、也不是左臂），3.4.72 之前把它当 0 用，结果 classic 右臂
     * 被判成「不是手臂」，转去 {@link #renderType} 加载 jar 里根本不存在的
     * {@code yiyi_arm_right_classic.png} 占位 RL → 实机右臂整条紫黑格"乱码"。
     */
    private static final int ARM_NONE = -1;
    private static final int ARM_SLIM = 1;
    private static final int ARM_LAYER = 2;
    private static final int ARM_LEFT = 4;

    private static final Map<ResourceLocation, RenderType> CUTOUT_TYPES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, RenderType> TRANSLUCENT_TYPES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, RenderType> SKIN_TYPES = com.google.common.cache.CacheBuilder.newBuilder()
            .maximumSize(256).<ResourceLocation, RenderType>build().asMap();

    /** 渲染热路径复用（渲染线程独占；与 NpcModelRenderer 同一套做法）。 */
    private static final float[] POS = new float[3];
    private static final float[] ROT = new float[3];
    private static final float[] SCALE_XYZ = new float[3];
    private static final double[] SCRATCH = new double[3];
    private static final Quaternionf QUAT = new Quaternionf();
    /** 枪口骨枢轴（相机空间，格）。渲染线程独占，与其它 scratch 同一套做法。 */
    private static final Vector3f MUZZLE = new Vector3f();

    private YiyiKnifeRenderer() {}

    /**
     * 在相机空间画一帧。
     *
     * @param clip      {@link ViewmodelSkin#clip} 给的「模型 + 时刻」
     * @param animated  该皮肤的逐帧贴图表（{@link ViewmodelSkin#animatedTextures()}）
     * @param seconds   全局秒（{@code (gameTime + partialTick) / 20}），逐帧贴图的时钟
     * @param player    本地玩家（取皮肤：手臂用玩家自己的皮肤贴图）
     */
    public static void render(PoseStack poseStack, MultiBufferSource bufferSource,
                              NpcModelData.Model model, Clip clip,
                              Map<ResourceLocation, FrameTex> animated, double seconds,
                              int light, int overlay, AbstractClientPlayer player) {
        render(poseStack, bufferSource, model, clip, animated, seconds, light, overlay, player, null);
    }

    /**
     * 同上，外加枪口特效（{@code fx} 非空时，整具模型画完后在 {@code fx.bone()} 的枢轴叠两层四边形）。
     */
    public static void render(PoseStack poseStack, MultiBufferSource bufferSource,
                              NpcModelData.Model model, Clip clip,
                              Map<ResourceLocation, FrameTex> animated, double seconds,
                              int light, int overlay, AbstractClientPlayer player, MuzzleFx fx) {
        if (model == null || model.isEmpty() || clip == null || player == null) return;

        ResourceLocation skin = player.getSkin().texture();
        boolean slim = player.getSkin().model() == PlayerSkin.Model.SLIM;
        boolean caught = false;

        poseStack.pushPose();
        // 模型原点在脚底、作者按【站姿】骨架摆的（眼 1.62）→ 相机在眼睛：恒减去站姿眼高。
        // ★ 绝不能用 player.getEyeHeight()：潜行 1.27 / 游泳 0.4 / 体型缩放都会跟着变小，
        //   平移量一小模型就整体抬高，手臂和武器糊满镜头（3.4.79 修复）。
        poseStack.translate(0.0F, -Player.STANDING_DIMENSIONS.eyeHeight(), 0.0F);
        for (NpcModelData.Bone bone : model.bones()) {
            if (bone.parent() < 0) {
                caught |= renderBone(poseStack, bufferSource, model, bone, clip.time(), animated,
                        seconds, light, overlay, skin, slim, fx, false);
            }
        }
        poseStack.popPose();

        if (fx != null && caught) {
            poseStack.pushPose();
            poseStack.translate(MUZZLE.x, MUZZLE.y, MUZZLE.z);
            // 第一人称：pose stack 本来就在相机空间，XY 平面天然正对镜头，不用转。
            fx.draw(poseStack, bufferSource, clip.time(), light, false);
            poseStack.popPose();
        }
    }

    /**
     * 只画某个骨的子树（第三人称画枪用：从 {@code 枪} 开始，手臂不在里面）。
     *
     * <p>调用前 pose stack 必须已经是最外层的<span>模型空间</span>；
     * 不在这里做眼高平移——那是第一人称专属的。
     *
     * @return {@code true} = 找到了 {@code fx} 指定的枪口骨
     */
    public static boolean renderSubtree(PoseStack poseStack, MultiBufferSource bufferSource,
                                        NpcModelData.Model model, int boneId, float t,
                                        Map<ResourceLocation, FrameTex> animated, double seconds,
                                        int light, int overlay, MuzzleFx fx, boolean billboardFx) {
        if (model == null || model.isEmpty()) return false;
        NpcModelData.Bone[] bones = model.bones();
        if (boneId < 0 || boneId >= bones.length) return false;
        // 任意骨都可以：调用方的 pose stack 必须是「这个骨的父级坐标系」，
        // renderBone 自己会把这个骨的 pivot/pos/rot/scale 压进去。
        NpcModelData.Bone root = bones[boneId];
        boolean hit = renderBone(poseStack, bufferSource, model, root, t, animated, seconds,
                light, overlay, null, false, fx, true);
        if (fx != null && hit) {
            poseStack.pushPose();
            poseStack.translate(MUZZLE.x, MUZZLE.y, MUZZLE.z);
            fx.draw(poseStack, bufferSource, t, light, billboardFx);
            poseStack.popPose();
        }
        return hit;
    }

    /** 按名字找骨（烘焙时名字里的空格会被换成下划线，这里两种写法都接受）。 */
    public static int boneId(NpcModelData.Model model, String name) {
        if (model == null || name == null) return -1;
        NpcModelData.Bone[] bones = model.bones();
        for (int i = 0; i < bones.length; i++) {
            String n = bones[i].name();
            if (n == null) continue;
            if (n.equals(name) || n.equals(name.replace(' ', '_'))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * @return {@code true} = 这一趟命中了枪口骨（{@link #MUZZLE} 已写好坐标）
     */
    private static boolean renderBone(PoseStack poseStack, MultiBufferSource bufferSource,
                                   NpcModelData.Model model, NpcModelData.Bone bone, float t,
                                   Map<ResourceLocation, FrameTex> animated, double seconds,
                                   int light, int overlay,
                                   ResourceLocation skin, boolean slim,
                                   MuzzleFx fx, boolean captureMuzzle) {
        POS[0] = 0f; POS[1] = 0f; POS[2] = 0f;
        ROT[0] = 0f; ROT[1] = 0f; ROT[2] = 0f;
        SCALE_XYZ[0] = 1f; SCALE_XYZ[1] = 1f; SCALE_XYZ[2] = 1f;
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_POS), t, POS, SCRATCH);
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_ROT), t, ROT, SCRATCH);
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_SCALE), t, SCALE_XYZ, SCRATCH);
        // Blockbench 组静态 rotation 在动画角上逐轴相加（# srot，「一一刃」= −90/45/90）
        ROT[0] += bone.staticRotX();
        ROT[1] += bone.staticRotY();
        ROT[2] += bone.staticRotZ();

        poseStack.pushPose();
        poseStack.translate(POS[0] * NpcModelData.POS_UNIT, POS[1] * NpcModelData.POS_UNIT,
                POS[2] * NpcModelData.POS_UNIT);
        poseStack.translate(bone.pivotX(), bone.pivotY(), bone.pivotZ());
        // 枪口骨：记下枢轴在这一层的坐标（此时还没乘它自己的旋转/缩放，
        // 所以记的就是「枪口在相机空间的位置」）。muzzle 是无面的空骨，天然如此。
        boolean hit = false;
        if (captureMuzzle && fx != null && fx.bone() != null && fx.bone().equals(bone.name())) {
            poseStack.last().pose().getTranslation(MUZZLE);
            hit = true;
        }
        poseStack.mulPose(QUAT.rotationZYX(
                (float) Math.toRadians(ROT[2]), (float) Math.toRadians(ROT[1]),
                (float) Math.toRadians(ROT[0])));
        poseStack.scale(SCALE_XYZ[0], SCALE_XYZ[1], SCALE_XYZ[2]);
        poseStack.translate(-bone.pivotX(), -bone.pivotY(), -bone.pivotZ());

        PoseStack.Pose entry = poseStack.last();
        for (NpcModelData.Group group : model.groupsOf(bone.id())) {
            int arm = armVariant(group.texture());
            RenderType type;
            if (arm != ARM_NONE) {
                // 只画与玩家皮肤模型相符的那一套（classic 4px / slim 3px）
                if (((arm & ARM_SLIM) != 0) != slim) continue;
                type = skinType(skin);   // 里层/外层都是同一张皮肤贴图，靠 UV 行区分
            } else {
                type = renderType(group);
            }
            FrameTex anim = animated == null ? null : animated.get(group.texture());
            float vOffset = anim == null ? 0.0F : anim.vOffset(seconds);
            VertexConsumer vc = bufferSource.getBuffer(type);
            int groupLight = group.fullbright() ? LightTexture.FULL_BRIGHT : light;
            for (NpcModelData.Poly p : group.quads()) {
                for (int i = 0; i < 4; i++) {
                    vc.addVertex(entry, p.pos[i * 3], p.pos[i * 3 + 1], p.pos[i * 3 + 2])
                            .setColor(group.r(), group.g(), group.b(), group.a())
                            .setUv(p.uv[i * 2], p.uv[i * 2 + 1] + vOffset)
                            .setOverlay(overlay)
                            .setLight(groupLight)
                            .setNormal(entry, p.nx, p.ny, p.nz);
                }
            }
        }

        NpcModelData.Bone[] bones = model.bones();
        for (int child : bone.children()) {
            if (child >= 0 && child < bones.length) {
                hit |= renderBone(poseStack, bufferSource, model, bones[child], t, animated, seconds,
                        light, overlay, skin, slim, fx, captureMuzzle);
            }
        }
        poseStack.popPose();
        return hit;
    }

    /**
     * 手臂占位贴图识别：烘焙时为每条胳膊写 4 个 RL
     * （{@code yiyi_arm_{right|left}_{classic|slim}[_layer].png}）。这里按文件名解析成标志位。
     * 返回 {@link #ARM_NONE}（−1）= 不是手臂（武器/表情/特效贴图）。
     */
    private static int armVariant(ResourceLocation texture) {
        String path = texture.getPath();
        int slash = path.lastIndexOf('/');
        String name = slash < 0 ? path : path.substring(slash + 1);
        if (!name.startsWith("yiyi_arm_")) {
            return ARM_NONE;
        }
        int mask = 0;
        if (name.contains("_slim")) mask |= ARM_SLIM;
        if (name.contains("_layer")) mask |= ARM_LAYER;
        if (name.contains("_left")) mask |= ARM_LEFT;
        return mask;
    }

    /**
     * 玩家皮肤用的渲染类型。原版 {@code PlayerRenderer.renderHand} 里层走
     * {@code entitySolid}、外层（袖子）走 {@code entityTranslucent}；这里两层统一用
     * translucent——里层是满不透明像素，视觉等价，但不受四边形绕序影响（我们的顶点序
     * 来自 Blockbench 的 y-up 模型，不值得为了背面剔除赌一次）。
     */
    private static RenderType skinType(ResourceLocation skin) {
        return SKIN_TYPES.computeIfAbsent(skin, RenderType::entityTranslucent);
    }

    private static RenderType renderType(NpcModelData.Group group) {
        ResourceLocation texture = group.texture();
        return group.translucent()
                ? TRANSLUCENT_TYPES.computeIfAbsent(texture, RenderType::entityTranslucent)
                : CUTOUT_TYPES.computeIfAbsent(texture, RenderType::entityCutoutNoCull);
    }

    /** 固定 overlay（手部不需要受伤/附魔闪红）。 */
    public static int overlay() {
        return OverlayTexture.NO_OVERLAY;
    }
}
